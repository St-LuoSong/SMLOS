package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.KnowledgeExportDtos;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.entity.AsyncTask;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.mapper.AsyncTaskMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * TASK-016 多节点知识整合与样式化导出编排服务（REQ-003 2.6 / ADR-009 / ADR-010）：
 * 负责鉴权校验、多节点按树序聚合、PPTX 双模式大纲预览、DOC_EXPORT 异步任务投递与 MinIO 导出文件授权下载。
 */
@Service
public class KnowledgeExportService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeExportService.class);
    private static final Set<String> VALID_FORMATS = Set.of("DOCX", "PDF", "PPTX", "MARKDOWN");

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbNodeMapper kbNodeMapper;
    private final AsyncTaskMapper asyncTaskMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AiProviderService aiProviderService;
    private final MinioStorageService minioStorageService;
    private final AiPythonClient aiPythonClient;
    private final TaskSseHub taskSseHub;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    public KnowledgeExportService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbNodeMapper kbNodeMapper,
            AsyncTaskMapper asyncTaskMapper,
            KnowledgeBaseService knowledgeBaseService,
            AiProviderService aiProviderService,
            MinioStorageService minioStorageService,
            AiPythonClient aiPythonClient,
            TaskSseHub taskSseHub,
            ObjectMapper objectMapper
    ) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.asyncTaskMapper = asyncTaskMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.aiProviderService = aiProviderService;
        this.minioStorageService = minioStorageService;
        this.aiPythonClient = aiPythonClient;
        this.taskSseHub = taskSseHub;
        this.objectMapper = objectMapper;
    }

    public KnowledgeExportDtos.PptxOutlineResponse previewPptxOutline(
            AuthenticatedUser currentUser,
            Long kbId,
            KnowledgeExportDtos.PptxOutlineRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        List<Map<String, Object>> orderedNodes = collectOrderedExportNodes(kbId, request != null ? request.nodeIds() : null);
        if (orderedNodes.isEmpty()) {
            throw BusinessException.badRequest(40060, "当前知识库没有可供导出的知识节点，请先解析文档或新建节点");
        }

        String title = (request != null && request.title() != null && !request.title().isBlank())
                ? request.title().trim()
                : kb.getName() + " · 课程演示";
        String mode = (request != null && request.mode() != null && !request.mode().isBlank())
                ? request.mode().trim().toUpperCase(Locale.ROOT)
                : "DIRECT_MAP";

        Map<String, Object> pyBody = new LinkedHashMap<>();
        pyBody.put("title", title);
        pyBody.put("kb_name", kb.getName());
        pyBody.put("mode", mode);
        if (request != null && request.customInstruction() != null && !request.customInstruction().isBlank()) {
            pyBody.put("custom_instruction", request.customInstruction().trim());
        }
        pyBody.put("nodes", orderedNodes);

        AiProviderService.ResolvedProviderRuntime chatRuntime = null;
        if ("AI_OUTLINE".equals(mode)) {
            try {
                chatRuntime = aiProviderService.resolveRuntimeProvider(
                        currentUser,
                        "CHAT",
                        request != null ? request.providerId() : null,
                        "DOC_EXPORT"
                );
                if (chatRuntime != null) {
                    Map<String, Object> cp = new LinkedHashMap<>();
                    cp.put("litellm_model", chatRuntime.litellmModel());
                    cp.put("api_base", chatRuntime.config().getBaseUrl());
                    cp.put("api_key", chatRuntime.decryptedApiKey());
                    cp.put("supports_reasoning_effort", Integer.valueOf(1).equals(chatRuntime.config().getSupportsReasoningEffort()));
                    pyBody.put("chat_provider", cp);
                }
            } catch (Exception ignored) {
                // 未配置对话模型时由 ai-python 自动降级为直接映射大纲
            }
        }

        long startMs = System.currentTimeMillis();
        JsonNode result = aiPythonClient.generatePptxOutline(pyBody);
        int latencyMs = (int) Math.max(1L, System.currentTimeMillis() - startMs);

        if (chatRuntime != null && result.has("token_usage") && result.get("token_usage").isObject()) {
            JsonNode u = result.get("token_usage");
            aiProviderService.recordCallLog(
                    currentUser.userId(),
                    chatRuntime.config(),
                    "DOC_EXPORT",
                    u.path("prompt_tokens").asInt(0),
                    u.path("completion_tokens").asInt(0),
                    u.path("total_tokens").asInt(0),
                    latencyMs,
                    "SUCCESS",
                    null
            );
        }

        List<KnowledgeExportDtos.PptxSlideOutlineDto> slides = new ArrayList<>();
        if (result.has("slides") && result.get("slides").isArray()) {
            int idx = 1;
            for (JsonNode s : result.get("slides")) {
                List<String> bullets = new ArrayList<>();
                if (s.has("bullets") && s.get("bullets").isArray()) {
                    for (JsonNode b : s.get("bullets")) {
                        if (!b.asText("").isBlank()) bullets.add(b.asText());
                    }
                }
                slides.add(new KnowledgeExportDtos.PptxSlideOutlineDto(
                        s.path("slide_no").asInt(idx++),
                        s.path("title").asText("幻灯片"),
                        s.path("subtitle").asText(""),
                        bullets,
                        s.path("formula").asText(""),
                        s.path("image_url").asText(""),
                        s.path("speaker_notes").asText("")
                ));
            }
        }

        return new KnowledgeExportDtos.PptxOutlineResponse(
                result.path("mode").asText(mode),
                result.path("title").asText(title),
                slides
        );
    }

    @Transactional
    public TaskDtos.TaskResponse createExportTask(
            AuthenticatedUser currentUser,
            Long kbId,
            KnowledgeExportDtos.CreateExportRequest request
    ) {
        KnowledgeBase kb = requireOwnedKb(currentUser, kbId);
        String format = normalizeFormat(request != null ? request.format() : "DOCX");
        List<Map<String, Object>> orderedNodes = collectOrderedExportNodes(kbId, request != null ? request.nodeIds() : null);
        if (orderedNodes.isEmpty()) {
            throw BusinessException.badRequest(40060, "请至少选择一个包含内容的知识节点进行导出");
        }

        String title = (request != null && request.title() != null && !request.title().isBlank())
                ? request.title().trim()
                : kb.getName() + " · 知识整合文档";
        String ext = "MARKDOWN".equals(format) ? "md" : format.toLowerCase(Locale.ROOT);
        String taskUuid = UUID.randomUUID().toString();
        String idempotencyKey = "export:" + kbId + ":" + taskUuid.substring(0, 8);

        Map<String, Object> optionsMap = buildOptionsMap(request != null ? request.options() : null);
        List<Map<String, Object>> customSlidesList = serializeCustomSlides(request != null ? request.customSlides() : null);
        if ("PPTX".equals(format) && (customSlidesList == null || customSlidesList.isEmpty())) {
            customSlidesList = extractSlidesFromSlideDeckNodes(kbId, request != null ? request.nodeIds() : null);
        }

        Map<String, Object> taskPayload = new LinkedHashMap<>();
        taskPayload.put("filename", title + "." + ext);
        taskPayload.put("format", format);
        taskPayload.put("template", optionsMap.get("template"));
        taskPayload.put("nodeCount", orderedNodes.size());

        AsyncTask task = new AsyncTask();
        task.setTaskUuid(taskUuid);
        task.setIdempotencyKey(idempotencyKey);
        task.setUserId(currentUser.userId());
        task.setKbId(kbId);
        task.setTaskType("DOC_EXPORT");
        task.setStatus("QUEUED");
        task.setStageLabel("排队等待 " + format + " 排版导出");
        task.setProgressPercent(5);
        task.setPayloadJson(writeJson(taskPayload));
        asyncTaskMapper.insert(task);

        AsyncTask savedTask = asyncTaskMapper.selectById(task.getId());
        TaskDtos.TaskResponse initialResponse = toTaskResponse(savedTask != null ? savedTask : task, kb.getName(), title + "." + ext);
        taskSseHub.publishTaskUpdate(currentUser.userId(), initialResponse);

        Map<String, Object> dispatchBody = new LinkedHashMap<>();
        dispatchBody.put("task_uuid", taskUuid);
        dispatchBody.put("idempotency_key", idempotencyKey);
        dispatchBody.put("kb_id", String.valueOf(kbId));
        dispatchBody.put("kb_name", kb.getName());
        dispatchBody.put("title", title);
        dispatchBody.put("format", format);
        dispatchBody.put("nodes", orderedNodes);
        dispatchBody.put("options", optionsMap);
        if (customSlidesList != null && !customSlidesList.isEmpty()) {
            dispatchBody.put("custom_slides", customSlidesList);
        }
        dispatchBody.put("raw_bucket", minioStorageService.getRawBucket());
        dispatchBody.put("exports_bucket", minioStorageService.getExportsBucket());

        AsyncTask effectiveTask = savedTask != null ? savedTask : task;
        Runnable dispatchAction = () -> {
            try {
                aiPythonClient.dispatchDocExportTask(dispatchBody);
            } catch (Exception ex) {
                log.warn("Failed to dispatch DOC_EXPORT task {}: {}", taskUuid, ex.getMessage());
                effectiveTask.setStatus("FAILED");
                effectiveTask.setStageLabel("导出队列投递失败");
                effectiveTask.setProgressPercent(0);
                effectiveTask.setErrorMessage("投递导出任务失败（请确认 ai-python 与 Worker 已启动）：" + ex.getMessage());
                asyncTaskMapper.updateById(effectiveTask);
                taskSseHub.publishTaskUpdate(
                        currentUser.userId(),
                        toTaskResponse(effectiveTask, kb.getName(), title + "." + ext)
                );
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

    public DownloadedExportFile openExportedFileForDownload(
            AuthenticatedUser currentUser,
            String taskUuid
    ) {
        AsyncTask task = asyncTaskMapper.selectOne(
                new LambdaQueryWrapper<AsyncTask>().eq(AsyncTask::getTaskUuid, taskUuid).last("LIMIT 1")
        );
        if (task == null) {
            throw BusinessException.notFound(40430, "导出任务不存在");
        }
        if (!currentUser.userId().equals(task.getUserId())) {
            throw BusinessException.forbidden(40315, "无权下载他人的导出文件");
        }
        if (task.getKbId() != null && kbPermissionService != null) {
            kbPermissionService.requireReadAccess(currentUser, task.getKbId());
        }
        if (!"DOC_EXPORT".equalsIgnoreCase(task.getTaskType())) {
            throw BusinessException.badRequest(40061, "该任务不是文档导出任务");
        }
        if (!"COMPLETED".equalsIgnoreCase(task.getStatus())) {
            throw BusinessException.badRequest(40062, "导出任务尚未完成，当前状态：" + task.getStatus());
        }

        Map<String, Object> result = readMap(task.getResultJson());
        String bucket = String.valueOf(result.getOrDefault("exportBucket", minioStorageService.getExportsBucket()));
        String objectKey = result.get("exportObjectKey") != null ? String.valueOf(result.get("exportObjectKey")) : "";
        String filename = result.get("outputFilename") != null ? String.valueOf(result.get("outputFilename")) : "smlos-export.bin";
        String mimeType = result.get("mimeType") != null ? String.valueOf(result.get("mimeType")) : "application/octet-stream";
        long sizeBytes = result.get("sizeBytes") instanceof Number n ? n.longValue() : -1L;

        if (objectKey.isBlank()) {
            throw BusinessException.notFound(40431, "导出产物路径缺失，请重新发起导出");
        }
        InputStream stream = minioStorageService.downloadStream(bucket, objectKey);
        return new DownloadedExportFile(filename, mimeType, sizeBytes, stream);
    }

    List<Map<String, Object>> collectOrderedExportNodes(Long kbId, List<Long> requestedIds) {
        List<KbNode> allNodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, kbId)
                        .orderByAsc(KbNode::getSortOrder)
                        .orderByAsc(KbNode::getId)
        );
        if (allNodes.isEmpty()) {
            return List.of();
        }

        Set<Long> filterSet = (requestedIds != null && !requestedIds.isEmpty())
                ? new HashSet<>(requestedIds)
                : null;

        Map<Long, List<KbNode>> childrenMap = new HashMap<>();
        Set<Long> allIds = new HashSet<>();
        for (KbNode n : allNodes) {
            allIds.add(n.getId());
        }
        for (KbNode n : allNodes) {
            long pid = (n.getParentId() != null && allIds.contains(n.getParentId())) ? n.getParentId() : 0L;
            childrenMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(n);
        }
        for (List<KbNode> list : childrenMap.values()) {
            list.sort(Comparator.comparingInt((KbNode n) -> n.getSortOrder() != null ? n.getSortOrder() : 0)
                    .thenComparingLong(KbNode::getId));
        }

        List<Map<String, Object>> ordered = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        dfsCollect(0L, 1, childrenMap, filterSet, visited, ordered);
        return ordered;
    }

    private void dfsCollect(
            Long parentId,
            int level,
            Map<Long, List<KbNode>> childrenMap,
            Set<Long> filterSet,
            Set<Long> visited,
            List<Map<String, Object>> out
    ) {
        for (KbNode node : childrenMap.getOrDefault(parentId, List.of())) {
            if (!visited.add(node.getId())) continue;
            boolean include = (filterSet == null || filterSet.contains(node.getId()));
            if (include) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("node_id", String.valueOf(node.getId()));
                item.put("level", Math.min(level, 3));
                item.put("title", node.getTitle());
                item.put("summary", node.getSummary() != null ? node.getSummary() : "");
                item.put("content_markdown", node.getContentMarkdown() != null ? node.getContentMarkdown() : "");
                item.put("source_anchors", knowledgeBaseService.parseSourceAnchors(node.getSourceAnchorsJson()));
                out.add(item);
            }
            dfsCollect(node.getId(), include ? level + 1 : level, childrenMap, filterSet, visited, out);
        }
    }

    private Map<String, Object> buildOptionsMap(KnowledgeExportDtos.ExportOptionsDto opt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("template", opt != null && opt.template() != null && !opt.template().isBlank() ? opt.template().trim() : "academic_handout");
        map.put("paper_size", opt != null && opt.paperSize() != null && !opt.paperSize().isBlank() ? opt.paperSize().trim().toUpperCase(Locale.ROOT) : "A4");
        map.put("orientation", opt != null && opt.orientation() != null && !opt.orientation().isBlank() ? opt.orientation().trim().toUpperCase(Locale.ROOT) : "PORTRAIT");
        map.put("margin_preset", opt != null && opt.marginPreset() != null && !opt.marginPreset().isBlank() ? opt.marginPreset().trim().toUpperCase(Locale.ROOT) : "NORMAL");
        map.put("font_family", opt != null && opt.fontFamily() != null ? opt.fontFamily().trim() : "default");
        map.put("font_size_pt", opt != null && opt.fontSizePt() != null ? Math.max(9, Math.min(18, opt.fontSizePt())) : 11);
        map.put("include_toc", opt == null || opt.includeToc() == null || opt.includeToc());
        map.put("include_header_footer", opt == null || opt.includeHeaderFooter() == null || opt.includeHeaderFooter());
        map.put("include_page_numbers", opt == null || opt.includePageNumbers() == null || opt.includePageNumbers());
        map.put("include_source_anchors", opt == null || opt.includeSourceAnchors() == null || opt.includeSourceAnchors());
        if (opt != null && opt.headerText() != null && !opt.headerText().isBlank()) {
            map.put("header_text", opt.headerText().trim());
        }
        return map;
    }

    private List<Map<String, Object>> serializeCustomSlides(List<KnowledgeExportDtos.PptxSlideOutlineDto> slides) {
        if (slides == null || slides.isEmpty()) return null;
        List<Map<String, Object>> out = new ArrayList<>();
        int idx = 1;
        for (KnowledgeExportDtos.PptxSlideOutlineDto s : slides) {
            if (s == null || s.title() == null || s.title().isBlank()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("slide_no", s.slideNo() != null ? s.slideNo() : idx++);
            m.put("title", s.title().trim());
            m.put("subtitle", s.subtitle() != null ? s.subtitle().trim() : "");
            m.put("bullets", s.bullets() != null ? s.bullets() : List.of());
            m.put("formula", s.formula() != null ? s.formula().trim() : "");
            m.put("image_url", s.imageUrl() != null ? s.imageUrl().trim() : "");
            m.put("speaker_notes", s.speakerNotes() != null ? s.speakerNotes().trim() : "");
            if (s.layout() != null && !s.layout().isBlank()) {
                m.put("layout", s.layout().trim());
            }
            if (s.leftTitle() != null && !s.leftTitle().isBlank()) {
                m.put("left_title", s.leftTitle().trim());
            }
            if (s.leftBullets() != null && !s.leftBullets().isEmpty()) {
                m.put("left_bullets", s.leftBullets());
            }
            if (s.rightTitle() != null && !s.rightTitle().isBlank()) {
                m.put("right_title", s.rightTitle().trim());
            }
            if (s.rightBullets() != null && !s.rightBullets().isEmpty()) {
                m.put("right_bullets", s.rightBullets());
            }
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> extractSlidesFromSlideDeckNodes(Long kbId, List<Long> requestedIds) {
        if (requestedIds == null || requestedIds.isEmpty()) return null;
        List<KbNode> nodes = kbNodeMapper.selectList(
                new LambdaQueryWrapper<KbNode>()
                        .eq(KbNode::getKbId, kbId)
                        .in(KbNode::getId, requestedIds)
                        .eq(KbNode::getDocFormat, "SLIDE_DECK")
                        .orderByAsc(KbNode::getSortOrder)
                        .orderByAsc(KbNode::getId)
        );
        if (nodes.isEmpty()) return null;
        List<Map<String, Object>> slides = new ArrayList<>();
        int idx = 1;
        for (KbNode node : nodes) {
            if (node.getContentJson() == null || node.getContentJson().isBlank()) continue;
            try {
                JsonNode root = objectMapper.readTree(node.getContentJson());
                JsonNode arr = root.path("slides");
                if (!arr.isArray()) continue;
                for (JsonNode s : arr) {
                    String sTitle = s.path("title").asText("").trim();
                    if (sTitle.isBlank()) continue;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("slide_no", idx++);
                    m.put("layout", s.path("layout").asText("bullets"));
                    m.put("title", sTitle);
                    m.put("subtitle", s.path("subtitle").asText("").trim());
                    m.put("bullets", readStringList(s.path("bullets")));
                    m.put("formula", s.path("formula").asText("").trim());
                    m.put("image_url", s.path("imageUrl").asText(s.path("image_url").asText("")).trim());
                    m.put("speaker_notes", s.path("speakerNotes").asText(s.path("speaker_notes").asText("")).trim());
                    String leftTitle = s.path("leftTitle").asText(s.path("left_title").asText("")).trim();
                    String rightTitle = s.path("rightTitle").asText(s.path("right_title").asText("")).trim();
                    List<String> leftBullets = readStringList(s.has("leftBullets") ? s.path("leftBullets") : s.path("left_bullets"));
                    List<String> rightBullets = readStringList(s.has("rightBullets") ? s.path("rightBullets") : s.path("right_bullets"));
                    if (!leftTitle.isBlank()) m.put("left_title", leftTitle);
                    if (!leftBullets.isEmpty()) m.put("left_bullets", leftBullets);
                    if (!rightTitle.isBlank()) m.put("right_title", rightTitle);
                    if (!rightBullets.isEmpty()) m.put("right_bullets", rightBullets);
                    slides.add(m);
                }
            } catch (Exception ex) {
                log.warn("Failed to parse SLIDE_DECK json for node {}: {}", node.getId(), ex.getMessage());
            }
        }
        return slides.isEmpty() ? null : slides;
    }

    private List<String> readStringList(JsonNode arr) {
        if (arr == null || !arr.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonNode item : arr) {
            String text = item.asText("").trim();
            if (!text.isBlank()) out.add(text);
        }
        return out;
    }

    private String normalizeFormat(String raw) {
        if (raw == null || raw.isBlank()) return "DOCX";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("MD".equals(upper)) upper = "MARKDOWN";
        if (!VALID_FORMATS.contains(upper)) {
            throw BusinessException.badRequest(40063, "不支持的导出格式：" + raw + "（支持 DOCX/PDF/PPTX/MARKDOWN）");
        }
        return upper;
    }

    private KnowledgeBase requireOwnedKb(AuthenticatedUser currentUser, Long kbId) {
        if (kbPermissionService != null) {
            return kbPermissionService.requireReadAccess(currentUser, kbId);
        }
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "课程知识库不存在");
        }
        if (!currentUser.userId().equals(kb.getOwnerUserId())) {
            throw BusinessException.forbidden(40310, "无权操作他人的课程知识库");
        }
        return kb;
    }

    private TaskDtos.TaskResponse toTaskResponse(AsyncTask task, String kbName, String filename) {
        return new TaskDtos.TaskResponse(
                String.valueOf(task.getId()),
                task.getTaskUuid(),
                task.getKbId() != null ? String.valueOf(task.getKbId()) : null,
                kbName,
                null,
                filename,
                task.getTaskType(),
                task.getStatus(),
                task.getStageLabel(),
                task.getProgressPercent() != null ? task.getProgressPercent() : 0,
                readMap(task.getResultJson()),
                task.getErrorMessage(),
                task.getCreatedAt(),
                task.getUpdatedAt()
        );
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) return Collections.emptyMap();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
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

    public record DownloadedExportFile(String filename, String mimeType, long contentLength, InputStream stream) {}
}
