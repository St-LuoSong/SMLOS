package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ProviderDtos;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.entity.AsyncTask;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.AsyncTaskMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class AsyncTaskService {

    private static final Logger log = LoggerFactory.getLogger(AsyncTaskService.class);
    private static final String CANCEL_KEY_PREFIX = "smlos:task:cancel:";

    private final AsyncTaskMapper asyncTaskMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbSourceFileMapper sourceFileMapper;
    private final KbNodeMapper kbNodeMapper;
    private final AiProviderService aiProviderService;
    private final SystemSettingService systemSettingService;
    private final AiPythonClient aiPythonClient;
    private final TaskSseHub taskSseHub;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    public AsyncTaskService(
            AsyncTaskMapper asyncTaskMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbSourceFileMapper sourceFileMapper,
            KbNodeMapper kbNodeMapper,
            AiProviderService aiProviderService,
            SystemSettingService systemSettingService,
            AiPythonClient aiPythonClient,
            TaskSseHub taskSseHub,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper
    ) {
        this.asyncTaskMapper = asyncTaskMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.sourceFileMapper = sourceFileMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.aiProviderService = aiProviderService;
        this.systemSettingService = systemSettingService;
        this.aiPythonClient = aiPythonClient;
        this.taskSseHub = taskSseHub;
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
    }

    public TaskDtos.TaskResponse enqueueStage1Parse(
            AuthenticatedUser currentUser,
            KnowledgeBase kb,
            KbSourceFile file
    ) {
        String taskUuid = UUID.randomUUID().toString();
        String shortRand = taskUuid.substring(0, 8);
        String idempotencyKey = "stage1:" + file.getId() + ":" + shortRand;

        Map<String, Object> payloadMap = new LinkedHashMap<>();
        payloadMap.put("fileId", String.valueOf(file.getId()));
        payloadMap.put("filename", file.getOriginalFilename());
        payloadMap.put("fileExt", file.getFileExt());

        AsyncTask task = new AsyncTask();
        task.setTaskUuid(taskUuid);
        task.setIdempotencyKey(idempotencyKey);
        task.setUserId(currentUser.userId());
        task.setKbId(kb.getId());
        task.setTaskType("DOC_STAGE1");
        task.setStatus("QUEUED");
        task.setStageLabel("排队中");
        task.setProgressPercent(5);
        task.setPayloadJson(writeJson(payloadMap));
        asyncTaskMapper.insert(task);

        file.setStage1Status("QUEUED");
        file.setParseError(null);
        sourceFileMapper.updateById(file);

        AsyncTask savedTask = asyncTaskMapper.selectById(task.getId());
        TaskDtos.TaskResponse initialResponse = toTaskResponse(savedTask, Map.of(kb.getId(), kb.getName()));
        taskSseHub.publishTaskUpdate(currentUser.userId(), initialResponse);

        // 构造发往 ai-python 的无状态任务载荷（单次安全透传可选 Embedding / Vision 凭据）
        Map<String, Object> dispatchBody = new LinkedHashMap<>();
        dispatchBody.put("task_uuid", taskUuid);
        dispatchBody.put("idempotency_key", idempotencyKey);
        dispatchBody.put("kb_id", String.valueOf(kb.getId()));
        dispatchBody.put("file_id", String.valueOf(file.getId()));
        dispatchBody.put("original_filename", file.getOriginalFilename());
        dispatchBody.put("file_ext", file.getFileExt());
        dispatchBody.put("content_sha256", file.getContentSha256());
        dispatchBody.put("minio_bucket", file.getMinioBucket());
        dispatchBody.put("minio_object_key", file.getMinioObjectKey());

        Map<String, Object> embRuntime = tryResolveProviderRuntime(currentUser, "EMBEDDING", "EMBEDDING");
        if (embRuntime != null) {
            dispatchBody.put("embedding_provider", embRuntime);
        }
        Map<String, Object> visionRuntime = tryResolveProviderRuntime(currentUser, "VISION", "VISION_OCR");
        if (visionRuntime != null) {
            dispatchBody.put("vision_provider", visionRuntime);
        }

        Runnable dispatchAction = () -> {
            try {
                aiPythonClient.dispatchStage1Task(dispatchBody);
            } catch (Exception ex) {
                String err = "投递解析队列失败（请确认 ai-python 与 Worker 已启动）：" + ex.getMessage();
                log.warn("Failed to dispatch stage1 task {}: {}", taskUuid, ex.getMessage());
                savedTask.setStatus("FAILED");
                savedTask.setStageLabel("投递失败");
                savedTask.setProgressPercent(0);
                savedTask.setErrorMessage(truncate(err, 950));
                asyncTaskMapper.updateById(savedTask);

                file.setStage1Status("FAILED");
                file.setParseError(truncate(err, 950));
                sourceFileMapper.updateById(file);

                TaskDtos.TaskResponse failedResp = toTaskResponse(savedTask, Map.of(kb.getId(), kb.getName()));
                taskSseHub.publishTaskUpdate(currentUser.userId(), failedResp);
            }
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchAction.run();
                }
            });
        } else {
            dispatchAction.run();
        }

        return initialResponse;
    }

    public TaskDtos.TaskResponse triggerFileParse(AuthenticatedUser currentUser, Long kbId, Long fileId) {
        KnowledgeBase kb = requireEditableKb(currentUser, kbId);
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "原始资料文件不存在");
        }
        return enqueueStage1Parse(currentUser, kb, file);
    }

    @Transactional
    public TaskDtos.TaskResponse triggerFileStage2Deepening(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            TaskDtos.Stage2TriggerRequest request
    ) {
        KnowledgeBase kb = requireEditableKb(currentUser, kbId);
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "原始资料文件不存在");
        }
        if (!"COMPLETED".equalsIgnoreCase(file.getStage1Status())) {
            throw BusinessException.badRequest(40052, "请先等待阶段 1 解析向量化完成后再启动阶段 2 知识深化");
        }
        Integer pageStart = request != null ? request.pageStart() : null;
        Integer pageEnd = request != null ? request.pageEnd() : null;
        if (pageStart != null && pageEnd != null && pageStart > pageEnd) {
            throw BusinessException.badRequest(40053, "起始页码不能大于结束页码");
        }
        String customInstruction = request != null ? request.customInstruction() : null;
        return enqueueStage2Deepening(currentUser, kb, file, pageStart, pageEnd, customInstruction);
    }

    public record FileComplexityInfo(
            int complexPageCount,
            int formulaPageCount,
            int scannedPageCount,
            List<Integer> formulaPages,
            List<Integer> scannedPages,
            List<Integer> complexPages,
            boolean visionEnhanced
    ) {
        public static FileComplexityInfo empty() {
            return new FileComplexityInfo(0, 0, 0, List.of(), List.of(), List.of(), false);
        }
    }

    public Map<Long, FileComplexityInfo> getFileComplexitySummaryMap(Long kbId) {
        if (kbId == null) {
            return Collections.emptyMap();
        }
        List<AsyncTask> tasks = asyncTaskMapper.selectList(
                new LambdaQueryWrapper<AsyncTask>()
                        .eq(AsyncTask::getKbId, kbId)
                        .eq(AsyncTask::getStatus, "COMPLETED")
                        .in(AsyncTask::getTaskType, List.of("DOC_STAGE1", "DOC_VISION_ENHANCE"))
                        .orderByDesc(AsyncTask::getUpdatedAt)
                        .orderByDesc(AsyncTask::getId)
        );
        Map<Long, List<Integer>> formulaMap = new HashMap<>();
        Map<Long, List<Integer>> scannedMap = new HashMap<>();
        Map<Long, List<Integer>> complexMap = new HashMap<>();
        Set<Long> visionDoneSet = new HashSet<>();

        for (AsyncTask t : tasks) {
            Long fileId = extractFileIdFromPayload(t.getPayloadJson());
            if (fileId == null) {
                continue;
            }
            Map<String, Object> res = readMap(t.getResultJson());
            if ("DOC_VISION_ENHANCE".equalsIgnoreCase(t.getTaskType())) {
                if (Boolean.TRUE.equals(res.get("vision_enhanced"))
                        || toInt(res.get("enhanced_page_count"), 0) > 0) {
                    visionDoneSet.add(fileId);
                }
            } else if ("DOC_STAGE1".equalsIgnoreCase(t.getTaskType()) && !complexMap.containsKey(fileId)) {
                List<Integer> fPages = toIntList(res.get("formula_pages"));
                List<Integer> sPages = toIntList(res.get("scanned_pages"));
                List<Integer> cPages = toIntList(res.get("complex_pages"));
                if (cPages.isEmpty() && (!fPages.isEmpty() || !sPages.isEmpty())) {
                    Set<Integer> merged = new HashSet<>(fPages);
                    merged.addAll(sPages);
                    cPages = merged.stream().sorted().toList();
                }
                formulaMap.put(fileId, fPages);
                scannedMap.put(fileId, sPages);
                complexMap.put(fileId, cPages);
            }
        }

        Set<Long> allIds = new HashSet<>(complexMap.keySet());
        allIds.addAll(visionDoneSet);
        Map<Long, FileComplexityInfo> out = new HashMap<>();
        for (Long fid : allIds) {
            List<Integer> fPages = formulaMap.getOrDefault(fid, List.of());
            List<Integer> sPages = scannedMap.getOrDefault(fid, List.of());
            List<Integer> cPages = complexMap.getOrDefault(fid, List.of());
            out.put(fid, new FileComplexityInfo(
                    cPages.size(),
                    fPages.size(),
                    sPages.size(),
                    fPages,
                    sPages,
                    cPages,
                    visionDoneSet.contains(fid)
            ));
        }
        return out;
    }

    public TaskDtos.VisionEnhanceEstimateResponse estimateFileVisionEnhance(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            Integer pageStart,
            Integer pageEnd,
            Boolean onlyComplex,
            Long requestedProviderId
    ) {
        requireEditableKb(currentUser, kbId);
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "原始资料文件不存在");
        }
        if (!"pdf".equalsIgnoreCase(file.getFileExt())) {
            throw BusinessException.badRequest(40055, "当前仅支持对 PDF 文档进行按需 Vision 公式/扫描页精细解析");
        }

        FileComplexityInfo info = getFileComplexitySummaryMap(kbId).getOrDefault(fileId, FileComplexityInfo.empty());
        int totalPages = file.getPageCount() != null && file.getPageCount() > 0 ? file.getPageCount() : 1;

        List<ProviderDtos.ProviderResponse> visionProviders = aiProviderService.listVisibleProviders(currentUser, null, "VISION")
                .stream()
                .filter(p -> Boolean.TRUE.equals(p.enabled()))
                .toList();
        List<TaskDtos.VisionProviderOptionDto> providerOptions = visionProviders.stream()
                .map(p -> new TaskDtos.VisionProviderOptionDto(p.id(), p.name(), p.modelName(), p.scope()))
                .toList();

        ProviderDtos.ProviderResponse selectedProvider = null;
        if (requestedProviderId != null) {
            String targetId = String.valueOf(requestedProviderId);
            selectedProvider = visionProviders.stream()
                    .filter(p -> targetId.equals(p.id()))
                    .findFirst()
                    .orElse(null);
        }
        if (selectedProvider == null && !visionProviders.isEmpty()) {
            selectedProvider = visionProviders.stream()
                    .filter(ProviderDtos.ProviderResponse::isDefault)
                    .findFirst()
                    .orElse(visionProviders.get(0));
        }

        String modelName = selectedProvider != null ? selectedProvider.modelName() : null;
        boolean effectiveOnlyComplex = onlyComplex == null || onlyComplex;

        Map<String, Object> reqBody = new LinkedHashMap<>();
        reqBody.put("total_pages", totalPages);
        reqBody.put("formula_pages", info.formulaPages());
        reqBody.put("scanned_pages", info.scannedPages());
        reqBody.put("model_name", modelName);
        if (pageStart != null) reqBody.put("page_start", pageStart);
        if (pageEnd != null) reqBody.put("page_end", pageEnd);
        reqBody.put("only_complex", effectiveOnlyComplex);

        JsonNode est = aiPythonClient.estimateVisionEnhance(reqBody);
        List<Integer> targetPages = new ArrayList<>();
        if (est.has("target_pages") && est.get("target_pages").isArray()) {
            for (JsonNode n : est.get("target_pages")) {
                targetPages.add(n.asInt());
            }
        }

        return new TaskDtos.VisionEnhanceEstimateResponse(
                String.valueOf(kbId),
                String.valueOf(fileId),
                file.getOriginalFilename(),
                est.path("total_pages").asInt(totalPages),
                est.path("complex_page_count").asInt(info.complexPageCount()),
                est.path("formula_page_count").asInt(info.formulaPageCount()),
                est.path("scanned_page_count").asInt(info.scannedPageCount()),
                est.path("target_page_count").asInt(targetPages.size()),
                targetPages,
                est.path("estimated_input_tokens").asInt(0),
                est.path("estimated_output_tokens").asInt(0),
                est.path("estimated_total_tokens").asInt(0),
                est.path("estimated_seconds").asInt(0),
                selectedProvider != null,
                selectedProvider != null ? selectedProvider.id() : null,
                selectedProvider != null ? selectedProvider.name() : null,
                modelName,
                est.hasNonNull("matched_pricing_label") ? est.get("matched_pricing_label").asText() : null,
                est.path("price_matched").asBoolean(false),
                est.hasNonNull("input_price_per_1m_cny") ? est.get("input_price_per_1m_cny").asDouble() : null,
                est.hasNonNull("output_price_per_1m_cny") ? est.get("output_price_per_1m_cny").asDouble() : null,
                est.hasNonNull("estimated_cost_cny") ? est.get("estimated_cost_cny").asDouble() : null,
                est.hasNonNull("estimated_cost_usd") ? est.get("estimated_cost_usd").asDouble() : null,
                est.path("pricing_note").asText(""),
                info.visionEnhanced(),
                providerOptions
        );
    }

    @Transactional
    public TaskDtos.TaskResponse triggerFileVisionEnhance(
            AuthenticatedUser currentUser,
            Long kbId,
            Long fileId,
            TaskDtos.VisionEnhanceTriggerRequest request
    ) {
        KnowledgeBase kb = requireEditableKb(currentUser, kbId);
        KbSourceFile file = sourceFileMapper.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "原始资料文件不存在");
        }
        if (!"pdf".equalsIgnoreCase(file.getFileExt())) {
            throw BusinessException.badRequest(40055, "当前仅支持对 PDF 文档启动 Vision 精细解析");
        }
        if (!"COMPLETED".equalsIgnoreCase(file.getStage1Status())) {
            throw BusinessException.badRequest(40056, "请先等待阶段 1 基础解析完成后再启动 Vision 精细解析");
        }

        Integer pageStart = request != null ? request.pageStart() : null;
        Integer pageEnd = request != null ? request.pageEnd() : null;
        if (pageStart != null && pageEnd != null && pageStart > pageEnd) {
            throw BusinessException.badRequest(40053, "起始页码不能大于结束页码");
        }
        boolean onlyComplex = request == null || request.onlyComplex() == null || request.onlyComplex();
        Long providerId = request != null ? request.providerId() : null;
        String customInstruction = request != null ? request.customInstruction() : null;

        AiProviderService.ResolvedProviderRuntime visionRuntime = aiProviderService.resolveRuntimeProvider(
                currentUser, "VISION", providerId, "DOC_VISION_ENHANCE"
        );
        if (visionRuntime == null) {
            throw BusinessException.badRequest(40057, "尚未配置可用的 VISION 视觉模型，请先前往「AI 模型配置」添加支持多模态识图的模型");
        }

        FileComplexityInfo info = getFileComplexitySummaryMap(kbId).getOrDefault(fileId, FileComplexityInfo.empty());
        String taskUuid = UUID.randomUUID().toString();
        String idempotencyKey = "vision:" + file.getId() + ":" + System.currentTimeMillis();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileId", String.valueOf(file.getId()));
        payload.put("filename", file.getOriginalFilename());
        payload.put("fileExt", file.getFileExt());
        payload.put("onlyComplex", onlyComplex);
        payload.put("visionModel", visionRuntime.config().getModelName());
        if (pageStart != null) payload.put("pageStart", pageStart);
        if (pageEnd != null) payload.put("pageEnd", pageEnd);

        AsyncTask task = new AsyncTask();
        task.setTaskUuid(taskUuid);
        task.setIdempotencyKey(idempotencyKey);
        task.setUserId(currentUser.userId());
        task.setKbId(kb.getId());
        task.setTaskType("DOC_VISION_ENHANCE");
        task.setStatus("QUEUED");
        task.setStageLabel("已入队等待 Vision 公式与复杂页精细解析");
        task.setProgressPercent(5);
        task.setPayloadJson(writeJson(payload));
        asyncTaskMapper.insert(task);

        AsyncTask savedTask = asyncTaskMapper.selectById(task.getId());
        TaskDtos.TaskResponse initialResponse = toTaskResponse(savedTask, Map.of(kb.getId(), kb.getName()));
        taskSseHub.publishTaskUpdate(currentUser.userId(), initialResponse);

        Map<String, Object> visionMap = new LinkedHashMap<>();
        visionMap.put("litellm_model", visionRuntime.litellmModel());
        visionMap.put("api_base", visionRuntime.config().getBaseUrl());
        visionMap.put("api_key", visionRuntime.decryptedApiKey());

        Map<String, Object> dispatchBody = new LinkedHashMap<>();
        dispatchBody.put("task_uuid", taskUuid);
        dispatchBody.put("idempotency_key", idempotencyKey);
        dispatchBody.put("kb_id", String.valueOf(kb.getId()));
        dispatchBody.put("file_id", String.valueOf(file.getId()));
        dispatchBody.put("original_filename", file.getOriginalFilename());
        dispatchBody.put("content_sha256", file.getContentSha256());
        dispatchBody.put("minio_bucket", file.getMinioBucket());
        dispatchBody.put("minio_object_key", file.getMinioObjectKey());
        dispatchBody.put("complex_pages", info.complexPages());
        dispatchBody.put("only_complex", onlyComplex);
        if (pageStart != null) dispatchBody.put("page_start", pageStart);
        if (pageEnd != null) dispatchBody.put("page_end", pageEnd);
        if (customInstruction != null && !customInstruction.isBlank()) {
            dispatchBody.put("custom_instruction", truncate(customInstruction.trim(), 500));
        }
        dispatchBody.put("vision_provider", visionMap);

        Map<String, Object> embeddingRuntime = tryResolveProviderRuntime(currentUser, "EMBEDDING", "DOC_VISION_ENHANCE");
        if (embeddingRuntime != null) {
            dispatchBody.put("embedding_provider", embeddingRuntime);
        }

        Runnable dispatchAction = () -> {
            try {
                aiPythonClient.dispatchVisionEnhanceTask(dispatchBody);
            } catch (Exception ex) {
                String err = "投递 Vision 精细解析任务失败：" + ex.getMessage();
                log.warn("Failed to dispatch vision enhance task {}: {}", taskUuid, ex.getMessage());
                savedTask.setStatus("FAILED");
                savedTask.setStageLabel("Vision 任务投递失败");
                savedTask.setProgressPercent(0);
                savedTask.setErrorMessage(truncate(err, 950));
                asyncTaskMapper.updateById(savedTask);
                TaskDtos.TaskResponse failedResp = toTaskResponse(savedTask, Map.of(kb.getId(), kb.getName()));
                taskSseHub.publishTaskUpdate(currentUser.userId(), failedResp);
            }
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchAction.run();
                }
            });
        } else {
            dispatchAction.run();
        }

        return initialResponse;
    }

    @Transactional
    public TaskDtos.TaskResponse enqueueStage2Deepening(
            AuthenticatedUser currentUser,
            KnowledgeBase kb,
            KbSourceFile file,
            Integer pageStart,
            Integer pageEnd,
            String customInstruction
    ) {
        String taskUuid = UUID.randomUUID().toString();
        String idempotencyKey = "stage2:" + file.getId() + ":" + System.currentTimeMillis();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileId", String.valueOf(file.getId()));
        payload.put("filename", file.getOriginalFilename());
        payload.put("fileExt", file.getFileExt());
        if (pageStart != null) payload.put("pageStart", pageStart);
        if (pageEnd != null) payload.put("pageEnd", pageEnd);
        if (customInstruction != null && !customInstruction.isBlank()) {
            payload.put("customInstruction", truncate(customInstruction.trim(), 500));
        }

        AsyncTask task = new AsyncTask();
        task.setTaskUuid(taskUuid);
        task.setIdempotencyKey(idempotencyKey);
        task.setUserId(currentUser.userId());
        task.setKbId(kb.getId());
        task.setTaskType("DOC_STAGE2");
        task.setStatus("QUEUED");
        task.setStageLabel("已入队等待阶段 2 知识深化");
        task.setProgressPercent(5);
        task.setPayloadJson(writeJson(payload));
        asyncTaskMapper.insert(task);

        file.setStage2Status("EXTRACTING");
        sourceFileMapper.updateById(file);

        AsyncTask savedTask = asyncTaskMapper.selectById(task.getId());
        TaskDtos.TaskResponse initialResponse = toTaskResponse(savedTask, Map.of(kb.getId(), kb.getName()));
        taskSseHub.publishTaskUpdate(currentUser.userId(), initialResponse);

        Map<String, Object> dispatchBody = new LinkedHashMap<>();
        dispatchBody.put("task_uuid", taskUuid);
        dispatchBody.put("idempotency_key", idempotencyKey);
        dispatchBody.put("kb_id", String.valueOf(kb.getId()));
        dispatchBody.put("file_id", String.valueOf(file.getId()));
        dispatchBody.put("original_filename", file.getOriginalFilename());
        if (pageStart != null) dispatchBody.put("page_start", pageStart);
        if (pageEnd != null) dispatchBody.put("page_end", pageEnd);
        if (customInstruction != null && !customInstruction.isBlank()) {
            dispatchBody.put("custom_instruction", truncate(customInstruction.trim(), 500));
        }

        Map<String, Object> chatRuntime = tryResolveProviderRuntime(currentUser, "CHAT", "DOC_STAGE2");
        if (chatRuntime != null) {
            dispatchBody.put("chat_provider", chatRuntime);
        }

        Runnable dispatchAction = () -> {
            try {
                aiPythonClient.dispatchStage2Task(dispatchBody);
            } catch (Exception ex) {
                String err = "投递阶段 2 深化队列失败（请确认 ai-python 与 Worker 已启动）：" + ex.getMessage();
                log.warn("Failed to dispatch stage2 task {}: {}", taskUuid, ex.getMessage());
                savedTask.setStatus("FAILED");
                savedTask.setStageLabel("深化投递失败");
                savedTask.setProgressPercent(0);
                savedTask.setErrorMessage(truncate(err, 950));
                asyncTaskMapper.updateById(savedTask);

                file.setStage2Status("FAILED");
                sourceFileMapper.updateById(file);

                TaskDtos.TaskResponse failedResp = toTaskResponse(savedTask, Map.of(kb.getId(), kb.getName()));
                taskSseHub.publishTaskUpdate(currentUser.userId(), failedResp);
            }
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchAction.run();
                }
            });
        } else {
            dispatchAction.run();
        }

        return initialResponse;
    }

    @Transactional
    public Map<String, Object> handleTaskCallback(String taskUuid, TaskDtos.TaskCallbackRequest request) {
        AsyncTask task = asyncTaskMapper.selectOne(
                new LambdaQueryWrapper<AsyncTask>().eq(AsyncTask::getTaskUuid, taskUuid)
        );
        if (task == null) {
            throw BusinessException.notFound(40430, "任务不存在: " + taskUuid);
        }

        // 幂等保护：已取消任务不再被旧的 RUNNING/COMPLETED 回调覆盖
        if ("CANCELLED".equals(task.getStatus()) && !"CANCELLED".equalsIgnoreCase(request.status())) {
            return Map.of("status", "ignored_cancelled", "taskUuid", taskUuid);
        }

        String nextStatus = request.status() != null ? request.status().toUpperCase() : task.getStatus();
        task.setStatus(nextStatus);
        if (request.stageLabel() != null) {
            task.setStageLabel(truncate(request.stageLabel(), 64));
        }
        if (request.progressPercent() != null) {
            int pct = Math.max(0, Math.min(100, request.progressPercent()));
            task.setProgressPercent(pct);
        }
        if (request.result() != null) {
            task.setResultJson(writeJson(request.result()));
        }
        if (request.errorMessage() != null) {
            task.setErrorMessage(truncate(request.errorMessage(), 950));
        } else if ("COMPLETED".equals(nextStatus) || "RUNNING".equals(nextStatus)) {
            task.setErrorMessage(null);
        }
        asyncTaskMapper.updateById(task);

        Long fileId = parseLongOrNull(request.fileId());
        if (fileId == null) {
            fileId = extractFileIdFromPayload(task.getPayloadJson());
        }

        boolean shouldAutoChainStage2 = false;
        KbSourceFile autoChainFile = null;

        if (fileId != null) {
            KbSourceFile file = sourceFileMapper.selectById(fileId);
            if (file != null) {
                if ("DOC_VISION_ENHANCE".equalsIgnoreCase(task.getTaskType())) {
                    if ("COMPLETED".equals(nextStatus)
                            && request.outlineNodes() != null
                            && !request.outlineNodes().isEmpty()) {
                        mergeVisionEnhancedOutlineNodes(task.getUserId(), file, request.outlineNodes());
                    }
                } else if ("DOC_STAGE2".equalsIgnoreCase(task.getTaskType())) {
                    if (request.fileStage2Status() != null) {
                        file.setStage2Status(request.fileStage2Status().toUpperCase());
                    } else if ("COMPLETED".equals(nextStatus)) {
                        file.setStage2Status("COMPLETED");
                    } else if ("FAILED".equals(nextStatus)) {
                        file.setStage2Status("FAILED");
                    } else if ("CANCELLED".equals(nextStatus)) {
                        file.setStage2Status("SKIPPED");
                    } else {
                        file.setStage2Status("EXTRACTING");
                    }
                    sourceFileMapper.updateById(file);

                    if ("COMPLETED".equals(nextStatus)
                            && request.deepenedTree() != null
                            && !request.deepenedTree().isEmpty()) {
                        syncDeepenedOutlineNodes(task.getUserId(), file, request.deepenedTree());
                    }
                } else {
                    if (request.fileStage1Status() != null) {
                        file.setStage1Status(request.fileStage1Status().toUpperCase());
                    } else {
                        file.setStage1Status(nextStatus);
                    }
                    if (request.pageCount() != null && request.pageCount() > 0) {
                        file.setPageCount(request.pageCount());
                    }
                    if ("FAILED".equals(nextStatus)) {
                        file.setParseError(truncate(request.errorMessage(), 950));
                    } else if ("COMPLETED".equals(nextStatus)) {
                        file.setParseError(null);
                        // REQ-003 2.4 智能分层：超大文档标记 AWAITING_CONFIRM 等待手动确认；中小型文档若未跳过则自动衔接阶段 2
                        int largeThreshold = systemSettingService.getLargeDocPageThreshold();
                        if (!"SKIPPED".equalsIgnoreCase(file.getStage2Status())
                                && file.getPageCount() != null
                                && file.getPageCount() > largeThreshold) {
                            file.setStage2Status("AWAITING_CONFIRM");
                        } else if ("PENDING".equalsIgnoreCase(file.getStage2Status())
                                && request.outlineNodes() != null
                                && !request.outlineNodes().isEmpty()) {
                            shouldAutoChainStage2 = true;
                            autoChainFile = file;
                        }
                    }
                    sourceFileMapper.updateById(file);

                    if ("COMPLETED".equals(nextStatus) && request.outlineNodes() != null && !request.outlineNodes().isEmpty()) {
                        syncBasicOutlineNodes(task.getUserId(), file, request.outlineNodes());
                    }
                }
            }
        }

        AsyncTask refreshed = asyncTaskMapper.selectById(task.getId());
        Map<Long, String> kbNames = resolveKbNames(List.of(refreshed));
        TaskDtos.TaskResponse response = toTaskResponse(refreshed, kbNames);
        taskSseHub.publishTaskUpdate(task.getUserId(), response);

        if (shouldAutoChainStage2 && autoChainFile != null && task.getKbId() != null) {
            KnowledgeBase kb = knowledgeBaseMapper.selectById(task.getKbId());
            if (kb != null) {
                AuthenticatedUser ownerActor = new AuthenticatedUser(
                        task.getUserId(), "system-chain", "USER", 0L, "auto-stage2", java.time.Instant.now().plusSeconds(300)
                );
                enqueueStage2Deepening(ownerActor, kb, autoChainFile, null, null, null);
            }
        }

        return Map.of("status", "accepted", "taskUuid", taskUuid, "taskStatus", nextStatus);
    }

    public List<TaskDtos.TaskResponse> listUserTasks(
            AuthenticatedUser currentUser,
            Long kbId,
            String statusFilter,
            int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        LambdaQueryWrapper<AsyncTask> query = new LambdaQueryWrapper<AsyncTask>()
                .eq(AsyncTask::getUserId, currentUser.userId())
                .orderByDesc(AsyncTask::getCreatedAt)
                .last("LIMIT " + safeLimit);
        if (kbId != null) {
            query.eq(AsyncTask::getKbId, kbId);
        }
        if (statusFilter != null && !statusFilter.isBlank()) {
            query.eq(AsyncTask::getStatus, statusFilter.trim().toUpperCase());
        }
        List<AsyncTask> tasks = asyncTaskMapper.selectList(query);
        Map<Long, String> kbNames = resolveKbNames(tasks);
        return tasks.stream().map(t -> toTaskResponse(t, kbNames)).toList();
    }

    public TaskDtos.TaskResponse retryTask(AuthenticatedUser currentUser, String taskUuid) {
        AsyncTask task = requireOwnedTask(currentUser, taskUuid);
        Long fileId = extractFileIdFromPayload(task.getPayloadJson());
        if (fileId == null || task.getKbId() == null) {
            throw BusinessException.badRequest(40050, "该任务缺少关联原件信息，无法重试");
        }
        if ("DOC_STAGE2".equalsIgnoreCase(task.getTaskType())) {
            Map<String, Object> oldPayload = readMap(task.getPayloadJson());
            Integer pageStart = oldPayload.get("pageStart") instanceof Number n ? n.intValue() : null;
            Integer pageEnd = oldPayload.get("pageEnd") instanceof Number n ? n.intValue() : null;
            String customInstruction = oldPayload.get("customInstruction") != null
                    ? String.valueOf(oldPayload.get("customInstruction"))
                    : null;
            return triggerFileStage2Deepening(
                    currentUser,
                    task.getKbId(),
                    fileId,
                    new TaskDtos.Stage2TriggerRequest(pageStart, pageEnd, customInstruction)
            );
        }
        if ("DOC_VISION_ENHANCE".equalsIgnoreCase(task.getTaskType())) {
            Map<String, Object> oldPayload = readMap(task.getPayloadJson());
            Integer pageStart = oldPayload.get("pageStart") instanceof Number n ? n.intValue() : null;
            Integer pageEnd = oldPayload.get("pageEnd") instanceof Number n ? n.intValue() : null;
            Boolean onlyComplex = oldPayload.get("onlyComplex") instanceof Boolean b ? b : Boolean.TRUE;
            Long providerId = null;
            if (oldPayload.get("providerId") != null) {
                try {
                    providerId = Long.parseLong(String.valueOf(oldPayload.get("providerId")));
                } catch (NumberFormatException ignored) {
                    // ignore
                }
            }
            String customInstruction = oldPayload.get("customInstruction") != null
                    ? String.valueOf(oldPayload.get("customInstruction"))
                    : null;
            return triggerFileVisionEnhance(
                    currentUser,
                    task.getKbId(),
                    fileId,
                    new TaskDtos.VisionEnhanceTriggerRequest(pageStart, pageEnd, onlyComplex, providerId, customInstruction)
            );
        }
        return triggerFileParse(currentUser, task.getKbId(), fileId);
    }

    private KnowledgeBase requireEditableKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireEditAccess(currentUser, kbId);
        }
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "知识库不存在");
        }
        if (!currentUser.userId().equals(kb.getOwnerUserId())) {
            throw BusinessException.forbidden(40310, "无权操作他人的知识库");
        }
        return kb;
    }

    @Transactional
    public TaskDtos.TaskResponse cancelTask(AuthenticatedUser currentUser, String taskUuid) {
        AsyncTask task = requireOwnedTask(currentUser, taskUuid);
        if (task.getKbId() != null && kbPermissionService != null) {
            kbPermissionService.requireEditAccess(currentUser, task.getKbId());
        }
        if ("COMPLETED".equals(task.getStatus()) || "FAILED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) {
            throw BusinessException.badRequest(40051, "任务已处于终态（" + task.getStatus() + "），无需取消");
        }

        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis != null) {
            try {
                redis.opsForValue().set(CANCEL_KEY_PREFIX + taskUuid, "1", Duration.ofHours(1));
            } catch (Exception ex) {
                log.warn("Failed to set cancel flag in Valkey for {}: {}", taskUuid, ex.getMessage());
            }
        }

        task.setStatus("CANCELLED");
        task.setStageLabel("已取消");
        asyncTaskMapper.updateById(task);

        Long fileId = extractFileIdFromPayload(task.getPayloadJson());
        if (fileId != null) {
            KbSourceFile file = sourceFileMapper.selectById(fileId);
            if (file != null) {
                file.setStage1Status("CANCELLED");
                sourceFileMapper.updateById(file);
            }
        }

        AsyncTask refreshed = asyncTaskMapper.selectById(task.getId());
        TaskDtos.TaskResponse resp = toTaskResponse(refreshed, resolveKbNames(List.of(refreshed)));
        taskSseHub.publishTaskUpdate(currentUser.userId(), resp);
        return resp;
    }

    @Transactional
    public void deleteTask(AuthenticatedUser currentUser, String taskUuid) {
        AsyncTask task = requireOwnedTask(currentUser, taskUuid);
        // 若任务仍处于排队或运行态，先写入取消标志避免 Worker 继续回写
        if ("QUEUED".equals(task.getStatus()) || "RUNNING".equals(task.getStatus())) {
            StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
            if (redis != null) {
                try {
                    redis.opsForValue().set(CANCEL_KEY_PREFIX + taskUuid, "1", Duration.ofHours(1));
                } catch (Exception ex) {
                    log.warn("Failed to set cancel flag before deleting task {}: {}", taskUuid, ex.getMessage());
                }
            }
        }
        asyncTaskMapper.deleteById(task.getId());
    }

    /**
     * 按页码精准回写 Vision LLM 还原的高精度 LaTeX 正文，严格保护 is_user_edited = 1 人工成果，且不影响未选中的页面。
     */
    private void mergeVisionEnhancedOutlineNodes(
            Long userId,
            KbSourceFile file,
            List<TaskDtos.OutlineNodePayload> enhancedNodes
    ) {
        String fileIdStr = String.valueOf(file.getId());
        List<KbNode> allNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, file.getKbId())
                        .orderByAsc(KbNode::getParentId)
                        .orderByAsc(KbNode::getSortOrder)
                        .orderByAsc(KbNode::getId)
        );

        KbNode rootNode = null;
        Map<Integer, KbNode> editableByPage = new HashMap<>();
        int maxSort = 0;

        for (KbNode node : allNodes) {
            if (node.isNativeDocument() || !referencesOnlyFile(node.getSourceAnchorsJson(), fileIdStr)) {
                continue;
            }
            if (Long.valueOf(0L).equals(node.getParentId())) {
                rootNode = node;
                continue;
            }
            if (node.getSortOrder() != null && node.getSortOrder() > maxSort) {
                maxSort = node.getSortOrder();
            }
            if (Integer.valueOf(0).equals(node.getIsUserEdited())) {
                Integer pno = extractPrimaryPageNo(node.getSourceAnchorsJson());
                if (pno != null && !editableByPage.containsKey(pno)) {
                    editableByPage.put(pno, node);
                }
            }
        }

        if (rootNode == null) {
            rootNode = new KbNode();
            rootNode.setKbId(file.getKbId());
            rootNode.setParentId(0L);
            rootNode.setNodeType("CHAPTER");
            rootNode.setTitle(truncate(file.getOriginalFilename(), 240));
            rootNode.setSummary("Vision 精细解析文档目录");
            rootNode.setSourceAnchorsJson(buildAnchorJson(file.getId(), file.getOriginalFilename(), 1, "文档首页"));
            rootNode.setIsUserEdited(0);
            rootNode.setSourceFileRemoved(0);
            rootNode.setSortOrder(0);
            rootNode.setVersion(1);
            rootNode.setLastModifiedBy(userId);
            kbNodeMapper.insert(rootNode);
        }

        for (TaskDtos.OutlineNodePayload item : enhancedNodes) {
            int pno = item.pageNo() != null && item.pageNo() > 0 ? item.pageNo() : 1;
            String title = truncate(item.title() != null ? item.title() : "第 " + pno + " 页", 240);
            String loc = item.locationLabel() != null ? item.locationLabel() : ("第 " + pno + " 页 (Vision LaTeX)");
            KbNode target = editableByPage.get(pno);
            if (target != null) {
                target.setTitle(title);
                target.setSummary(truncate(item.summary(), 500));
                target.setContentMarkdown(item.summary());
                target.setSourceAnchorsJson(buildAnchorJson(file.getId(), file.getOriginalFilename(), pno, loc));
                target.setLastModifiedBy(userId);
                kbNodeMapper.updateById(target);
            } else {
                KbNode created = new KbNode();
                created.setKbId(file.getKbId());
                created.setParentId(rootNode.getId());
                created.setNodeType("CONCEPT");
                created.setTitle(title);
                created.setSummary(truncate(item.summary(), 500));
                created.setContentMarkdown(item.summary());
                created.setSourceAnchorsJson(buildAnchorJson(file.getId(), file.getOriginalFilename(), pno, loc));
                created.setIsUserEdited(0);
                created.setSourceFileRemoved(0);
                created.setSortOrder(pno);
                created.setVersion(1);
                created.setLastModifiedBy(userId);
                kbNodeMapper.insert(created);
            }
        }
    }

    private Integer extractPrimaryPageNo(String anchorsJson) {
        if (anchorsJson == null || anchorsJson.isBlank()) {
            return null;
        }
        try {
            JsonNode arr = objectMapper.readTree(anchorsJson);
            if (arr.isArray() && !arr.isEmpty() && arr.get(0).hasNonNull("pageNo")) {
                return arr.get(0).get("pageNo").asInt();
            }
        } catch (Exception ignored) {
            // ignore
        }
        return null;
    }

    private List<Integer> toIntList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>();
        for (Object item : list) {
            int val = toInt(item, -1);
            if (val > 0) {
                out.add(val);
            }
        }
        return out;
    }

    private int toInt(Object raw, int defaultVal) {
        if (raw == null) return defaultVal;
        if (raw instanceof Number num) return num.intValue();
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }

    private void syncBasicOutlineNodes(
            Long userId,
            KbSourceFile file,
            List<TaskDtos.OutlineNodePayload> outlineNodes
    ) {
        // 先删除该原件此前自动生成且未被人工修改（is_user_edited = 0）的旧基础目录节点，保护人工编辑成果
        String fileIdStr = String.valueOf(file.getId());
        List<KbNode> existingNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, file.getKbId())
                        .eq(KbNode::getAssetOrigin, "SOURCE")
                        .eq(KbNode::getIsUserEdited, 0)
        );
        for (KbNode node : existingNodes) {
            if (referencesOnlyFile(node.getSourceAnchorsJson(), fileIdStr)) {
                kbNodeMapper.deleteById(node.getId());
            }
        }

        // 创建文档级根目录节点
        KbNode rootNode = new KbNode();
        rootNode.setKbId(file.getKbId());
        rootNode.setParentId(0L);
        rootNode.setNodeType("CHAPTER");
        rootNode.setTitle(truncate(file.getOriginalFilename(), 240));
        rootNode.setSummary("阶段 1 自动提取的基础文档目录（共 " + outlineNodes.size() + " 个节点）");
        rootNode.setSourceAnchorsJson(buildAnchorJson(file.getId(), file.getOriginalFilename(), 1, "文档首页"));
        rootNode.setIsUserEdited(0);
        rootNode.setSourceFileRemoved(0);
        rootNode.setSortOrder(0);
        rootNode.setVersion(1);
        rootNode.setLastModifiedBy(userId);
        kbNodeMapper.insert(rootNode);

        int sort = 1;
        for (TaskDtos.OutlineNodePayload item : outlineNodes) {
            KbNode child = new KbNode();
            child.setKbId(file.getKbId());
            child.setParentId(rootNode.getId());
            child.setNodeType("CONCEPT");
            child.setTitle(truncate(item.title() != null ? item.title() : "知识点 " + sort, 240));
            child.setSummary(truncate(item.summary(), 500));
            child.setContentMarkdown(item.summary());
            child.setSourceAnchorsJson(buildAnchorJson(
                    file.getId(),
                    file.getOriginalFilename(),
                    item.pageNo() != null ? item.pageNo() : 1,
                    item.locationLabel() != null ? item.locationLabel() : "第 1 页"
            ));
            child.setIsUserEdited(0);
            child.setSourceFileRemoved(0);
            child.setSortOrder(sort++);
            child.setVersion(1);
            child.setLastModifiedBy(userId);
            kbNodeMapper.insert(child);
        }
    }

    private void syncDeepenedOutlineNodes(
            Long userId,
            KbSourceFile file,
            List<TaskDtos.DeepenedNodePayload> deepenedTree
    ) {
        // 严格保护 is_user_edited = 1 的人工成果，仅清理该原件此前自动生成且未被编辑的节点
        String fileIdStr = String.valueOf(file.getId());
        List<KbNode> existingNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, file.getKbId())
                        .eq(KbNode::getAssetOrigin, "SOURCE")
                        .eq(KbNode::getIsUserEdited, 0)
        );
        for (KbNode node : existingNodes) {
            if (referencesOnlyFile(node.getSourceAnchorsJson(), fileIdStr)) {
                kbNodeMapper.deleteById(node.getId());
            }
        }

        KbNode rootNode = new KbNode();
        rootNode.setKbId(file.getKbId());
        rootNode.setParentId(0L);
        rootNode.setNodeType("CHAPTER");
        rootNode.setTitle(truncate(file.getOriginalFilename(), 240));
        rootNode.setSummary("阶段 2 知识深化结构树（共 " + deepenedTree.size() + " 个核心章节）");
        rootNode.setSourceAnchorsJson(buildAnchorJson(file.getId(), file.getOriginalFilename(), 1, "文档首页"));
        rootNode.setIsUserEdited(0);
        rootNode.setSourceFileRemoved(0);
        rootNode.setSortOrder(0);
        rootNode.setVersion(1);
        rootNode.setLastModifiedBy(userId);
        kbNodeMapper.insert(rootNode);

        insertDeepenedChildren(userId, file, rootNode.getId(), deepenedTree, 1);
    }

    private void insertDeepenedChildren(
            Long userId,
            KbSourceFile file,
            Long parentId,
            List<TaskDtos.DeepenedNodePayload> items,
            int depth
    ) {
        if (items == null || items.isEmpty() || depth > 5) {
            return;
        }
        int sort = 1;
        for (TaskDtos.DeepenedNodePayload item : items) {
            KbNode node = new KbNode();
            node.setKbId(file.getKbId());
            node.setParentId(parentId);
            String type = item.nodeType() != null && !item.nodeType().isBlank()
                    ? item.nodeType().toUpperCase()
                    : (depth == 1 ? "CHAPTER" : "CONCEPT");
            node.setNodeType(type);
            node.setTitle(truncate(item.title() != null ? item.title() : "知识点 " + sort, 240));
            node.setSummary(truncate(item.summary(), 500));

            StringBuilder md = new StringBuilder();
            if (item.contentMarkdown() != null && !item.contentMarkdown().isBlank()) {
                md.append(item.contentMarkdown().trim());
            } else if (item.summary() != null) {
                md.append(item.summary().trim());
            }
            if (item.relations() != null && !item.relations().isEmpty()) {
                md.append("\n\n---\n**关联知识点**：");
                List<String> relParts = new ArrayList<>();
                for (Map<String, Object> rel : item.relations()) {
                    Object target = rel.get("target_title");
                    Object rtype = rel.get("relation_type");
                    if (target != null && !String.valueOf(target).isBlank()) {
                        relParts.add(target + (rtype != null ? "（" + rtype + "）" : ""));
                    }
                }
                md.append(String.join("、", relParts));
            }
            node.setContentMarkdown(md.toString());
            int pno = item.pageNo() != null ? item.pageNo() : 1;
            String loc = item.locationLabel() != null && !item.locationLabel().isBlank()
                    ? item.locationLabel()
                    : "第 " + pno + " 页";
            node.setSourceAnchorsJson(buildAnchorJson(file.getId(), file.getOriginalFilename(), pno, loc));
            node.setIsUserEdited(0);
            node.setSourceFileRemoved(0);
            node.setSortOrder(sort++);
            node.setVersion(1);
            node.setLastModifiedBy(userId);
            kbNodeMapper.insert(node);

            if (item.children() != null && !item.children().isEmpty()) {
                insertDeepenedChildren(userId, file, node.getId(), item.children(), depth + 1);
            }
        }
    }

    private boolean referencesOnlyFile(String anchorsJson, String targetFileId) {
        if (anchorsJson == null || anchorsJson.isBlank()) {
            return false;
        }
        try {
            JsonNode arr = objectMapper.readTree(anchorsJson);
            if (!arr.isArray() || arr.isEmpty()) {
                return false;
            }
            Set<String> ids = new HashSet<>();
            for (JsonNode n : arr) {
                String fid = n.path("file_id").asText("");
                if (!fid.isBlank()) {
                    ids.add(fid);
                }
            }
            return ids.size() == 1 && ids.contains(targetFileId);
        } catch (Exception ignored) {
            return false;
        }
    }

    private String buildAnchorJson(Long fileId, String filename, int pageNo, String locationLabel) {
        Map<String, Object> anchor = new LinkedHashMap<>();
        anchor.put("file_id", String.valueOf(fileId));
        anchor.put("filename", filename);
        anchor.put("page_no", pageNo);
        anchor.put("location_label", locationLabel);
        return writeJson(List.of(anchor));
    }

    private Map<String, Object> tryResolveProviderRuntime(
            AuthenticatedUser currentUser,
            String capability,
            String scene
    ) {
        try {
            AiProviderService.ResolvedProviderRuntime runtime =
                    aiProviderService.resolveRuntimeProvider(currentUser, capability, null, scene);
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("litellm_model", runtime.litellmModel());
            map.put("api_base", runtime.config().getBaseUrl());
            map.put("api_key", runtime.decryptedApiKey());
            return map;
        } catch (Exception ignored) {
            return null;
        }
    }

    private AsyncTask requireOwnedTask(AuthenticatedUser currentUser, String taskUuid) {
        AsyncTask task = asyncTaskMapper.selectOne(
                new LambdaQueryWrapper<AsyncTask>().eq(AsyncTask::getTaskUuid, taskUuid)
        );
        if (task == null) {
            throw BusinessException.notFound(40430, "异步任务不存在");
        }
        if (!currentUser.userId().equals(task.getUserId())) {
            throw BusinessException.forbidden(40311, "无权操作他人的异步任务");
        }
        return task;
    }

    private Map<Long, String> resolveKbNames(List<AsyncTask> tasks) {
        Set<Long> kbIds = new HashSet<>();
        for (AsyncTask t : tasks) {
            if (t.getKbId() != null) {
                kbIds.add(t.getKbId());
            }
        }
        if (kbIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<KnowledgeBase> kbs = knowledgeBaseMapper.selectByIds(kbIds);
        Map<Long, String> map = new HashMap<>();
        for (KnowledgeBase kb : kbs) {
            map.put(kb.getId(), kb.getName());
        }
        return map;
    }

    private TaskDtos.TaskResponse toTaskResponse(AsyncTask task, Map<Long, String> kbNames) {
        Map<String, Object> payload = readMap(task.getPayloadJson());
        Map<String, Object> result = readMap(task.getResultJson());
        String fileId = payload.get("fileId") != null ? String.valueOf(payload.get("fileId")) : null;
        String filename = payload.get("filename") != null ? String.valueOf(payload.get("filename")) : null;
        return new TaskDtos.TaskResponse(
                String.valueOf(task.getId()),
                task.getTaskUuid(),
                task.getKbId() != null ? String.valueOf(task.getKbId()) : null,
                task.getKbId() != null ? kbNames.getOrDefault(task.getKbId(), "课程知识库") : null,
                fileId,
                filename,
                task.getTaskType(),
                task.getStatus(),
                task.getStageLabel(),
                task.getProgressPercent() != null ? task.getProgressPercent() : 0,
                result.isEmpty() ? null : result,
                task.getErrorMessage(),
                task.getCreatedAt(),
                task.getUpdatedAt()
        );
    }

    private Long extractFileIdFromPayload(String payloadJson) {
        Map<String, Object> map = readMap(payloadJson);
        return parseLongOrNull(map.get("fileId") != null ? String.valueOf(map.get("fileId")) : null);
    }

    private Long parseLongOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private String truncate(String raw, int maxLen) {
        if (raw == null) {
            return null;
        }
        return raw.length() > maxLen ? raw.substring(0, maxLen) : raw;
    }
}
