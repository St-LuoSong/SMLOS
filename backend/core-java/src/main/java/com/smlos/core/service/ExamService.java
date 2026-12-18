package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.AsyncTask;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.entity.ExamPaperQuestion;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbQuestionBank;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.WorkgroupMember;
import com.smlos.core.mapper.AsyncTaskMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.ExamPaperQuestionMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbQuestionBankMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.WorkgroupMemberMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ExamService {

    private static final Logger log = LoggerFactory.getLogger(ExamService.class);

    public static final Set<String> VALID_QUESTION_TYPES = Set.of(
            "SINGLE_CHOICE", "MULTI_CHOICE", "TRUE_FALSE",
            "FILL_BLANK", "SHORT_ANSWER", "CALCULATION", "COMPREHENSIVE", "PROGRAMMING"
    );
    public static final Set<String> VALID_DIFFICULTIES = Set.of("EASY", "MEDIUM", "HARD", "HELL");
    public static final Set<String> VALID_MODES = Set.of("AI_ONLY", "BANK_ONLY", "HYBRID");
    public static final Set<String> VALID_MULTI_POLICIES = Set.of("HALF_ON_PARTIAL", "STRICT_ALL_ONLY");
    public static final int MAX_SPEC_COUNT = 50;
    public static final int MAX_PAPER_QUESTIONS = 120;
    private static final String[] CN_SECTION_NUMS = {"一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二"};

    private final ExamPaperMapper paperMapper;
    private final ExamPaperQuestionMapper paperQuestionMapper;
    private final KbQuestionBankMapper questionBankMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbNodeMapper kbNodeMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private AsyncTaskMapper asyncTaskMapper;
    @Autowired(required = false)
    private MinioStorageService minioStorageService;
    @Autowired(required = false)
    private TaskSseHub taskSseHub;
    @Autowired(required = false)
    private WorkgroupMemberMapper workgroupMemberMapper;
    @Autowired(required = false)
    private ExamAttemptMapper examAttemptMapper;

    public void setExportDeps(
            AsyncTaskMapper asyncTaskMapper,
            MinioStorageService minioStorageService,
            TaskSseHub taskSseHub,
            WorkgroupMemberMapper workgroupMemberMapper
    ) {
        this.asyncTaskMapper = asyncTaskMapper;
        this.minioStorageService = minioStorageService;
        this.taskSseHub = taskSseHub;
        this.workgroupMemberMapper = workgroupMemberMapper;
    }

    public void setExamAttemptMapper(ExamAttemptMapper examAttemptMapper) {
        this.examAttemptMapper = examAttemptMapper;
    }

    public ExamService(
            ExamPaperMapper paperMapper,
            ExamPaperQuestionMapper paperQuestionMapper,
            KbQuestionBankMapper questionBankMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbNodeMapper kbNodeMapper,
            KnowledgeBaseService knowledgeBaseService,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            ObjectMapper objectMapper
    ) {
        this.paperMapper = paperMapper;
        this.paperQuestionMapper = paperQuestionMapper;
        this.questionBankMapper = questionBankMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.knowledgeBaseService = knowledgeBaseService;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.objectMapper = objectMapper;
    }

    public List<ExamDtos.PaperSummaryResponse> listPapers(
            AuthenticatedUser currentUser,
            String keyword,
            Long kbId,
            String status
    ) {
        LambdaQueryWrapper<ExamPaper> query = new LambdaQueryWrapper<ExamPaper>()
                .eq(ExamPaper::getUserId, currentUser.userId())
                .orderByDesc(ExamPaper::getUpdatedAt)
                .orderByDesc(ExamPaper::getId);

        if (kbId != null) {
            // 多知识库试卷需在内存中匹配 kb_ids_json，避免漏查非首库关联试卷
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(ExamPaper::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }

        List<ExamPaper> papers = paperMapper.selectList(query);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            papers = papers.stream()
                    .filter(p -> (p.getTitle() != null && p.getTitle().toLowerCase(Locale.ROOT).contains(kw))
                            || (p.getDescription() != null && p.getDescription().toLowerCase(Locale.ROOT).contains(kw)))
                    .toList();
        }
        if (kbId != null) {
            papers = papers.stream()
                    .filter(p -> kbId.equals(p.getKbId()) || parsePaperKbIds(p).contains(kbId))
                    .toList();
        }
        Set<Long> allKbIds = new HashSet<>();
        for (ExamPaper p : papers) {
            allKbIds.addAll(parsePaperKbIds(p));
        }
        Map<Long, String> kbNames = resolveKbNames(new ArrayList<>(allKbIds));
        return papers.stream().map(p -> toPaperSummary(p, kbNames)).toList();
    }

    @Transactional
    public ExamDtos.PaperPreviewDetailResponse generatePaper(
            AuthenticatedUser currentUser,
            ExamDtos.GenerateExamRequest req
    ) {
        // 1. 解析多知识库 ID 并逐库严格鉴权（REQ-012 / ADR-019）
        List<Long> targetKbIds = resolveRequestedKbIds(req);
        List<KnowledgeBase> targetKbs = new ArrayList<>();
        for (Long kid : targetKbIds) {
            targetKbs.add(knowledgeBaseService.requireReadableKb(currentUser, kid));
        }
        KnowledgeBase primaryKb = targetKbs.get(0);
        Long primaryKbId = primaryKb.getId();
        List<String> targetKbNames = targetKbs.stream().map(KnowledgeBase::getName).toList();

        if (req.openAt() != null && req.deadlineAt() != null && !req.deadlineAt().isAfter(req.openAt())) {
            throw BusinessException.badRequest(40071, "考试截止时间必须晚于开放时间");
        }

        String mode = normalizeEnum(req.generationMode(), VALID_MODES, "AI_ONLY", "不支持的组卷模式");
        String multiPolicy = normalizeEnum(req.multiChoicePolicy(), VALID_MULTI_POLICIES, "HALF_ON_PARTIAL", "不支持的多选判分策略");
        int duration = req.durationMinutes() != null ? req.durationMinutes() : 60;
        int reuseRatio = req.bankReuseRatio() != null ? Math.max(0, Math.min(req.bankReuseRatio(), 100)) : 50;

        // 2. 跨多库校验并加载选中的知识节点上下文
        List<Long> selectedNodeIds = parseIdList(req.kbNodeIds());
        List<KbNode> selectedNodes = loadOwnedNodes(targetKbIds, selectedNodeIds);
        if (selectedNodes.isEmpty()) {
            // 未显式勾选节点时，从每个所选知识库均衡抽取目录节点确保多库覆盖
            int perKbLimit = Math.max(4, Math.min(16, 24 / Math.max(1, targetKbIds.size())));
            for (Long kid : targetKbIds) {
                selectedNodes.addAll(kbNodeMapper.selectList(
                        new LambdaQueryWrapper<KbNode>()
                                .eq(KbNode::getKbId, kid)
                                .orderByAsc(KbNode::getParentId)
                                .orderByAsc(KbNode::getSortOrder)
                                .last("LIMIT " + perKbLimit)
                ));
            }
        }

        // 3. 构建大题分区元数据并拆分“题库抽题”与“AI 现出新题”配额
        Map<Integer, ExamDtos.PaperSectionDto> declaredSections = new LinkedHashMap<>();
        if (req.sections() != null) {
            for (ExamDtos.PaperSectionDto sec : req.sections()) {
                if (sec != null && sec.sectionNo() >= 1) {
                    declaredSections.put(sec.sectionNo(), sec);
                }
            }
        }

        List<ExamPaperQuestion> draftQuestions = new ArrayList<>();
        List<Map<String, Object>> aiSpecs = new ArrayList<>();
        Set<Long> usedBankIds = new HashSet<>();
        int totalRequested = 0;
        int specIndex = 0;

        for (ExamDtos.QuestionTypeSpecRequest spec : req.specs()) {
            specIndex++;
            String qType = normalizeEnum(spec.questionType(), VALID_QUESTION_TYPES, null, "不支持的题型：" + spec.questionType());
            String diff = normalizeEnum(spec.difficulty(), VALID_DIFFICULTIES, "MEDIUM", "不支持的难度：" + spec.difficulty());
            double score = roundScore(spec.score());
            if (score <= 0 || score > 100) {
                throw BusinessException.badRequest(40072, "单题分值必须在 0.5 到 100 之间");
            }
            int count = spec.count();
            if (count < 1 || count > MAX_SPEC_COUNT) {
                throw BusinessException.badRequest(40073, "单题型出题数量必须在 1 到 " + MAX_SPEC_COUNT + " 之间");
            }
            totalRequested += count;
            if (totalRequested > MAX_PAPER_QUESTIONS) {
                throw BusinessException.badRequest(40073, "单次组卷最多支持 " + MAX_PAPER_QUESTIONS + " 道题");
            }

            int secNo = (spec.sectionNo() != null && spec.sectionNo() >= 1) ? spec.sectionNo() : specIndex;
            final int resolvedSecNo = secNo;
            final String resolvedQType = qType;
            declaredSections.computeIfAbsent(resolvedSecNo, k -> new ExamDtos.PaperSectionDto(
                    k,
                    (spec.sectionTitle() != null && !spec.sectionTitle().isBlank())
                            ? spec.sectionTitle().trim()
                            : defaultSectionTitle(k, resolvedQType),
                    spec.sectionDescription() != null ? spec.sectionDescription().trim() : "",
                    resolvedQType,
                    0.0,
                    0
            ));

            int wantFromBank = switch (mode) {
                case "BANK_ONLY" -> count;
                case "HYBRID" -> (int) Math.round(count * (reuseRatio / 100.0));
                default -> 0;
            };

            int pickedFromBank = 0;
            if (wantFromBank > 0) {
                List<KbQuestionBank> picked = pickFromQuestionBank(
                        targetKbIds, currentUser.userId(), qType, diff, selectedNodeIds, usedBankIds, wantFromBank
                );
                for (KbQuestionBank bq : picked) {
                    usedBankIds.add(bq.getId());
                    ExamPaperQuestion pq = fromBankQuestion(bq, score);
                    pq.setSectionNo(resolvedSecNo);
                    draftQuestions.add(pq);
                    bq.setUsageCount((bq.getUsageCount() != null ? bq.getUsageCount() : 0) + 1);
                    questionBankMapper.updateById(bq);
                }
                pickedFromBank = picked.size();
            }

            if ("BANK_ONLY".equals(mode) && pickedFromBank < count) {
                throw BusinessException.badRequest(
                        40074,
                        "所选知识库题库中「" + qType + " / " + diff + "」题量不足（需要 " + count + " 题，当前仅 " + pickedFromBank + " 题），请切换为混合组卷或 AI 现出新题"
                );
            }

            int needAi = count - pickedFromBank;
            if (needAi > 0) {
                Map<String, Object> aiSpec = new LinkedHashMap<>();
                aiSpec.put("question_type", qType);
                aiSpec.put("difficulty", diff);
                aiSpec.put("score", score);
                aiSpec.put("count", needAi);
                aiSpec.put("section_no", resolvedSecNo);
                aiSpecs.add(aiSpec);
            }
        }

        // 4. 如需 AI 现出新题，解析模型凭据（含软限额拦截）并调用 ai-python 跨多库分批生成 + 校验
        if (!aiSpecs.isEmpty()) {
            Long providerId = parseOptionalId(req.providerId());
            AiProviderService.ResolvedProviderRuntime chatRuntime = resolveChatProvider(currentUser, providerId);
            AiProviderService.ResolvedProviderRuntime embRuntime = tryResolveEmbeddingProvider(currentUser);

            Map<String, Object> pyPayload = new LinkedHashMap<>();
            pyPayload.put("kb_id", String.valueOf(primaryKbId));
            pyPayload.put("kb_ids", targetKbIds.stream().map(String::valueOf).toList());
            pyPayload.put("kb_name", String.join(" / ", targetKbNames));
            pyPayload.put("kb_names", targetKbNames);
            pyPayload.put("node_contexts", buildNodeContextList(selectedNodes));
            pyPayload.put("question_specs", aiSpecs);
            if (req.customInstruction() != null && !req.customInstruction().isBlank()) {
                pyPayload.put("custom_instruction", req.customInstruction().trim());
            }
            if (req.reasoningEffort() != null && !req.reasoningEffort().isBlank()) {
                pyPayload.put("reasoning_effort", req.reasoningEffort().trim().toLowerCase(Locale.ROOT));
            }
            pyPayload.put("chat_provider", buildChatProviderMap(chatRuntime));
            if (embRuntime != null) {
                pyPayload.put("embedding_provider", buildEmbeddingProviderMap(embRuntime));
            }

            long startNanos = System.nanoTime();
            try {
                JsonNode pyResp = aiPythonClient.postInternalJson(
                        "/internal/v1/exam/generate",
                        pyPayload,
                        Duration.ofSeconds(240)
                );
                int latencyMs = pyResp.path("latency_ms").asInt((int) ((System.nanoTime() - startNanos) / 1_000_000L));
                JsonNode usage = pyResp.path("usage");
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "EXAM_GEN",
                        usage.path("prompt_tokens").asInt(0),
                        usage.path("completion_tokens").asInt(0),
                        usage.path("total_tokens").asInt(0),
                        latencyMs,
                        "SUCCESS",
                        null
                );

                JsonNode qArr = pyResp.path("questions");
                if (qArr.isArray()) {
                    for (JsonNode qn : qArr) {
                        draftQuestions.add(fromPythonGeneratedQuestion(qn));
                    }
                }
            } catch (Exception ex) {
                int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "EXAM_GEN",
                        0, 0, 0,
                        latencyMs,
                        "FAILED",
                        ex.getMessage()
                );
                throw ex;
            }
        }

        if (draftQuestions.isEmpty()) {
            throw BusinessException.badRequest(40075, "未能生成任何有效题目，请检查知识库内容或模型配置");
        }

        // 按大题分区稳定排序
        draftQuestions.sort(Comparator.comparingInt(q -> q.getSectionNo() != null ? q.getSectionNo() : 1));
        List<ExamDtos.PaperSectionDto> finalSections = rebuildSectionSummary(draftQuestions, declaredSections);

        // 5. 持久化 DRAFT 态试卷与题目明细
        ExamPaper paper = new ExamPaper();
        paper.setUserId(currentUser.userId());
        paper.setKbId(primaryKbId);
        paper.setTemplateId(parseOptionalId(req.templateId()));
        paper.setKbIdsJson(writeJson(targetKbIds.stream().map(String::valueOf).toList()));
        String defaultTitle = targetKbs.size() == 1
                ? primaryKb.getName() + " · 智能自测试卷"
                : primaryKb.getName() + " 等 " + targetKbs.size() + " 库联合试卷";
        String paperTitle = req.title() != null && !req.title().isBlank() ? req.title().trim() : defaultTitle;
        paper.setTitle(paperTitle.length() > 200 ? paperTitle.substring(0, 200) : paperTitle);
        paper.setDescription(req.description() != null ? req.description().trim() : null);
        paper.setStatus("DRAFT");
        paper.setGenerationMode(mode);
        paper.setMultiChoicePolicy(multiPolicy);
        paper.setConfigJson(writeJson(Map.of(
                "kbIds", targetKbIds.stream().map(String::valueOf).toList(),
                "kbNodeIds", selectedNodeIds.stream().map(String::valueOf).toList(),
                "bankReuseRatio", reuseRatio,
                "specs", req.specs()
        )));
        paper.setLayoutJson(writeJson(finalSections));
        paper.setOpenAt(req.openAt());
        paper.setDeadlineAt(req.deadlineAt());
        paper.setDurationMinutes(duration);
        paper.setExamScope("PERSONAL");
        paper.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");

        BigDecimal totalScore = BigDecimal.ZERO;
        for (ExamPaperQuestion q : draftQuestions) {
            totalScore = totalScore.add(q.getScore());
        }
        paper.setTotalScore(totalScore.setScale(1, RoundingMode.HALF_UP));
        paper.setQuestionCount(draftQuestions.size());
        paperMapper.insert(paper);

        int order = 1;
        for (ExamPaperQuestion q : draftQuestions) {
            q.setPaperId(paper.getId());
            q.setOrderNo(order++);
            if (q.getSectionNo() == null || q.getSectionNo() < 1) {
                q.setSectionNo(1);
            }
            paperQuestionMapper.insert(q);
        }

        return getPaperPreview(currentUser, paper.getId());
    }

    /**
     * 导出 Word / PDF 试卷（TASK-023 / REQ-012 / ADR-019）：
     * - STUDENT（学生版）：物理剔除 standard_answer / analysis / scoring_rubric，零答案泄露；
     * - TEACHER（教师答案版）：仅限试卷所有者、系统管理员或统考工作组 Owner/Admin，跨用户越权返回 403。
     */
    @Transactional
    public TaskDtos.TaskResponse exportPaper(
            AuthenticatedUser currentUser,
            Long paperId,
            ExamDtos.ExportExamPaperRequest req
    ) {
        ExamPaper paper = paperMapper.selectById(paperId);
        if (paper == null) {
            throw BusinessException.notFound(40440, "试卷不存在");
        }

        String format = (req != null && req.format() != null && !req.format().isBlank())
                ? req.format().trim().toUpperCase(Locale.ROOT)
                : "DOCX";
        if (!"DOCX".equals(format) && !"PDF".equals(format)) {
            throw BusinessException.badRequest(40081, "试卷导出仅支持 DOCX 或 PDF 格式");
        }
        String variant = (req != null && req.variant() != null && !req.variant().isBlank())
                ? req.variant().trim().toUpperCase(Locale.ROOT)
                : "STUDENT";
        if (!"STUDENT".equals(variant) && !"TEACHER".equals(variant)) {
            throw BusinessException.badRequest(40082, "试卷导出版本仅支持 STUDENT（学生版）或 TEACHER（教师答案版）");
        }
        boolean includeAnswerSpace = req == null || req.includeAnswerSpace() == null || req.includeAnswerSpace();

        boolean isOwnerOrSysAdmin = currentUser.userId().equals(paper.getUserId())
                || "ADMIN".equalsIgnoreCase(currentUser.role());
        boolean canExportStudent = isOwnerOrSysAdmin;
        boolean canExportTeacher = isOwnerOrSysAdmin;

        if (!isOwnerOrSysAdmin && "GROUP".equalsIgnoreCase(paper.getExamScope()) && paper.getTargetGroupId() != null) {
            if (workgroupMemberMapper != null) {
                WorkgroupMember member = workgroupMemberMapper.selectOne(
                        new LambdaQueryWrapper<WorkgroupMember>()
                                .eq(WorkgroupMember::getGroupId, paper.getTargetGroupId())
                                .eq(WorkgroupMember::getUserId, currentUser.userId())
                                .last("LIMIT 1")
                );
                if (member != null) {
                    canExportStudent = true;
                    String role = member.getRole() != null ? member.getRole().toUpperCase(Locale.ROOT) : "";
                    if ("OWNER".equals(role) || "ADMIN".equals(role)) {
                        canExportTeacher = true;
                    }
                }
            }
        }

        if (!canExportStudent) {
            throw BusinessException.forbidden(40340, "无权访问或导出该试卷");
        }
        if ("TEACHER".equals(variant) && !canExportTeacher) {
            throw BusinessException.forbidden(40345, "仅试卷创建者或工作组管理员可导出教师答案版，考生仅允许导出无答案学生版");
        }
        if (!canExportTeacher) {
            // 普通考生/组员导出学生版必须满足试卷已发布且已到达开考时间，防止考前泄题
            if (!"PUBLISHED".equalsIgnoreCase(paper.getStatus())) {
                throw BusinessException.forbidden(40346, "试卷尚未发布，暂不可导出");
            }
            if (paper.getOpenAt() != null && LocalDateTime.now().isBefore(paper.getOpenAt())) {
                throw BusinessException.forbidden(40347, "该考试尚未到达开放时间，开考前禁止导出试卷");
            }
        }

        List<ExamPaperQuestion> questions = paperQuestionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .eq(ExamPaperQuestion::getPaperId, paperId)
                        .orderByAsc(ExamPaperQuestion::getSectionNo)
                        .orderByAsc(ExamPaperQuestion::getOrderNo)
                        .orderByAsc(ExamPaperQuestion::getId)
        );
        if (questions.isEmpty()) {
            throw BusinessException.badRequest(40077, "试卷暂无题目，无法导出");
        }

        if (asyncTaskMapper == null || minioStorageService == null) {
            throw BusinessException.internalError("导出任务组件未初始化");
        }

        List<Long> kbIdList = parsePaperKbIds(paper);
        Map<Long, String> kbNamesMap = resolveKbNames(kbIdList);
        List<String> kbNameList = kbIdList.stream().map(id -> kbNamesMap.getOrDefault(id, "课程知识库")).toList();
        String kbDisplay = kbNameList.isEmpty() ? "课程知识库" : String.join(" / ", kbNameList);
        List<ExamDtos.PaperSectionDto> sections = resolvePaperSections(paper, questions);

        boolean isTeacher = "TEACHER".equals(variant);
        List<Map<String, Object>> exportedQuestions = new ArrayList<>();
        for (ExamPaperQuestion q : questions) {
            Map<String, Object> qm = new LinkedHashMap<>();
            qm.put("order_no", q.getOrderNo() != null ? q.getOrderNo() : 1);
            qm.put("section_no", q.getSectionNo() != null ? q.getSectionNo() : 1);
            qm.put("question_type", q.getQuestionType());
            qm.put("difficulty", q.getDifficulty() != null ? q.getDifficulty() : "MEDIUM");
            qm.put("score", q.getScore() != null ? q.getScore().doubleValue() : 0.0);
            qm.put("stem", q.getStem() != null ? q.getStem() : "");
            qm.put("options", parseOptions(q.getOptionsJson()));
            if (isTeacher) {
                // 仅教师版才允许序列化答案、解析与得分点
                qm.put("standard_answer", parseJsonObject(q.getStandardAnswerJson()));
                qm.put("analysis", q.getAnalysis() != null ? q.getAnalysis() : "");
                qm.put("scoring_rubric", parseRubric(q.getScoringRubricJson()));
            }
            exportedQuestions.add(qm);
        }

        String variantLabel = isTeacher ? "教师答案版" : "学生版";
        String exportTitle = paper.getTitle() + "（" + variantLabel + "）";
        String ext = format.toLowerCase(Locale.ROOT);
        String filename = exportTitle + "." + ext;
        String taskUuid = UUID.randomUUID().toString();
        String idempotencyKey = "exam-export:" + paperId + ":" + variant.toLowerCase(Locale.ROOT) + ":" + taskUuid.substring(0, 8);

        Map<String, Object> examPaperPayload = new LinkedHashMap<>();
        examPaperPayload.put("paper_id", String.valueOf(paper.getId()));
        examPaperPayload.put("title", paper.getTitle());
        examPaperPayload.put("description", paper.getDescription() != null ? paper.getDescription() : "");
        examPaperPayload.put("kb_names", kbNameList);
        examPaperPayload.put("duration_minutes", paper.getDurationMinutes() != null ? paper.getDurationMinutes() : 60);
        examPaperPayload.put("total_score", paper.getTotalScore() != null ? paper.getTotalScore().doubleValue() : 0.0);
        examPaperPayload.put("question_count", questions.size());
        examPaperPayload.put("variant", variant);
        examPaperPayload.put("include_answer_space", includeAnswerSpace);
        examPaperPayload.put("sections", sections);
        examPaperPayload.put("questions", exportedQuestions);

        AsyncTask task = new AsyncTask();
        task.setTaskUuid(taskUuid);
        task.setIdempotencyKey(idempotencyKey);
        task.setUserId(currentUser.userId());
        task.setKbId(paper.getKbId());
        task.setTaskType("DOC_EXPORT");
        task.setStatus("QUEUED");
        task.setStageLabel("排队等待试卷 " + variantLabel + " " + format + " 排版导出");
        task.setProgressPercent(5);
        task.setPayloadJson(writeJson(Map.of(
                "filename", filename,
                "format", format,
                "variant", variant,
                "paperId", String.valueOf(paperId),
                "questionCount", questions.size()
        )));
        asyncTaskMapper.insert(task);

        AsyncTask savedTask = asyncTaskMapper.selectById(task.getId());
        TaskDtos.TaskResponse initialResponse = toExportTaskResponse(savedTask != null ? savedTask : task, kbDisplay, filename);
        if (taskSseHub != null) {
            taskSseHub.publishTaskUpdate(currentUser.userId(), initialResponse);
        }

        Map<String, Object> dispatchBody = new LinkedHashMap<>();
        dispatchBody.put("task_uuid", taskUuid);
        dispatchBody.put("idempotency_key", idempotencyKey);
        dispatchBody.put("kb_id", String.valueOf(paper.getKbId()));
        dispatchBody.put("kb_name", kbDisplay);
        dispatchBody.put("title", exportTitle);
        dispatchBody.put("format", format);
        dispatchBody.put("nodes", List.of());
        dispatchBody.put("options", Map.of(
                "template", "academic_handout",
                "paper_size", "A4",
                "orientation", "PORTRAIT",
                "margin_preset", "NORMAL",
                "font_family", "default",
                "font_size_pt", 11,
                "include_toc", false,
                "include_header_footer", true,
                "include_page_numbers", true,
                "include_source_anchors", false
        ));
        dispatchBody.put("exam_paper", examPaperPayload);
        dispatchBody.put("raw_bucket", minioStorageService.getRawBucket());
        dispatchBody.put("exports_bucket", minioStorageService.getExportsBucket());

        AsyncTask effectiveTask = savedTask != null ? savedTask : task;
        Runnable dispatchAction = () -> {
            try {
                aiPythonClient.dispatchDocExportTask(dispatchBody);
            } catch (Exception ex) {
                log.warn("Failed to dispatch exam export task {}: {}", taskUuid, ex.getMessage());
                effectiveTask.setStatus("FAILED");
                effectiveTask.setStageLabel("试卷导出队列投递失败");
                effectiveTask.setProgressPercent(0);
                effectiveTask.setErrorMessage("投递试卷导出任务失败：" + ex.getMessage());
                asyncTaskMapper.updateById(effectiveTask);
                if (taskSseHub != null) {
                    taskSseHub.publishTaskUpdate(currentUser.userId(), toExportTaskResponse(effectiveTask, kbDisplay, filename));
                }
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

    public ExamDtos.PaperPreviewDetailResponse getPaperPreview(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        List<Long> kbIdList = parsePaperKbIds(paper);
        Map<Long, String> kbNames = resolveKbNames(kbIdList);
        List<ExamPaperQuestion> questions = paperQuestionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .eq(ExamPaperQuestion::getPaperId, paperId)
                        .orderByAsc(ExamPaperQuestion::getSectionNo)
                        .orderByAsc(ExamPaperQuestion::getOrderNo)
                        .orderByAsc(ExamPaperQuestion::getId)
        );
        return new ExamDtos.PaperPreviewDetailResponse(
                toPaperSummary(paper, kbNames),
                extractSelectedNodeIdsFromConfig(paper.getConfigJson()),
                questions.stream().map(this::toPreviewQuestion).toList()
        );
    }

    @Transactional
    public ExamDtos.PaperSummaryResponse updatePaperMeta(
            AuthenticatedUser currentUser,
            Long paperId,
            ExamDtos.UpdatePaperMetaRequest req
    ) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        if (req.title() != null && !req.title().isBlank()) {
            paper.setTitle(req.title().trim());
        }
        if (req.description() != null) {
            paper.setDescription(req.description().trim());
        }
        if (req.multiChoicePolicy() != null && !req.multiChoicePolicy().isBlank()) {
            paper.setMultiChoicePolicy(normalizeEnum(req.multiChoicePolicy(), VALID_MULTI_POLICIES, paper.getMultiChoicePolicy(), "不支持的多选策略"));
        }
        LocalDateTime nextOpen = req.openAt() != null ? req.openAt() : paper.getOpenAt();
        LocalDateTime nextDeadline = req.deadlineAt() != null ? req.deadlineAt() : paper.getDeadlineAt();
        if (nextOpen != null && nextDeadline != null && !nextDeadline.isAfter(nextOpen)) {
            throw BusinessException.badRequest(40071, "考试截止时间必须晚于开放时间");
        }
        paper.setOpenAt(req.openAt());
        paper.setDeadlineAt(req.deadlineAt());
        if (req.durationMinutes() != null) {
            paper.setDurationMinutes(req.durationMinutes());
        }
        paperMapper.updateById(paper);
        ExamPaper updated = paperMapper.selectById(paperId);
        Map<Long, String> kbNames = resolveKbNames(parsePaperKbIds(updated));
        return toPaperSummary(updated, kbNames);
    }

    @Transactional
    public ExamDtos.PreviewQuestionResponse updateQuestion(
            AuthenticatedUser currentUser,
            Long paperId,
            Long questionId,
            ExamDtos.UpdateQuestionRequest req
    ) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        ExamPaperQuestion question = requirePaperQuestion(paper.getId(), questionId);

        double score = roundScore(req.score());
        if (score <= 0 || score > 100) {
            throw BusinessException.badRequest(40072, "单题分值必须在 0.5 到 100 之间");
        }
        String difficulty = req.difficulty() != null && !req.difficulty().isBlank()
                ? normalizeEnum(req.difficulty(), VALID_DIFFICULTIES, question.getDifficulty(), "不支持的难度")
                : question.getDifficulty();

        question.setStem(req.stem().trim());
        question.setDifficulty(difficulty);
        question.setScore(BigDecimal.valueOf(score).setScale(1, RoundingMode.HALF_UP));
        if (req.options() != null) {
            question.setOptionsJson(writeJson(req.options()));
        }
        question.setStandardAnswerJson(writeJson(req.standardAnswer()));
        question.setAnalysis(req.analysis() != null ? req.analysis().trim() : "");
        if (req.scoringRubric() != null) {
            question.setScoringRubricJson(writeJson(req.scoringRubric()));
        }
        question.setSourceOrigin("USER_EDITED");
        question.setConsistencyStatus("PASSED");
        question.setConsistencyNotes("已由人工审核并编辑确认");
        paperQuestionMapper.updateById(question);

        recalculatePaperTotals(paper);
        return toPreviewQuestion(paperQuestionMapper.selectById(questionId));
    }

    @Transactional
    public ExamDtos.PreviewQuestionResponse regenerateQuestion(
            AuthenticatedUser currentUser,
            Long paperId,
            Long questionId,
            ExamDtos.RegenerateQuestionRequest req
    ) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        ExamPaperQuestion question = requirePaperQuestion(paper.getId(), questionId);
        KnowledgeBase kb = knowledgeBaseService.requireReadableKb(currentUser, paper.getKbId());

        String difficulty = req.difficulty() != null && !req.difficulty().isBlank()
                ? normalizeEnum(req.difficulty(), VALID_DIFFICULTIES, question.getDifficulty(), "不支持的难度")
                : question.getDifficulty();
        double score = req.score() != null ? roundScore(req.score()) : question.getScore().doubleValue();

        List<Long> paperKbIds = parsePaperKbIds(paper);
        List<Long> nodeIds = parseIdList(extractSelectedNodeIdsFromConfig(paper.getConfigJson()));
        List<KbNode> contextNodes = loadOwnedNodes(paperKbIds, nodeIds);
        if (contextNodes.isEmpty()) {
            contextNodes = kbNodeMapper.selectList(
                    new LambdaQueryWrapper<KbNode>()
                            .in(KbNode::getKbId, paperKbIds)
                            .orderByAsc(KbNode::getSortOrder)
                            .last("LIMIT 12")
            );
        }

        Long providerId = parseOptionalId(req.providerId());
        AiProviderService.ResolvedProviderRuntime chatRuntime = resolveChatProvider(currentUser, providerId);
        AiProviderService.ResolvedProviderRuntime embRuntime = tryResolveEmbeddingProvider(currentUser);

        Map<String, Object> pyPayload = new LinkedHashMap<>();
        pyPayload.put("kb_id", String.valueOf(paper.getKbId()));
        pyPayload.put("kb_name", kb.getName());
        pyPayload.put("node_contexts", buildNodeContextList(contextNodes));
        pyPayload.put("question_type", question.getQuestionType());
        pyPayload.put("difficulty", difficulty);
        pyPayload.put("score", score);
        pyPayload.put("previous_stem", question.getStem());
        if (req.customInstruction() != null && !req.customInstruction().isBlank()) {
            pyPayload.put("custom_instruction", req.customInstruction().trim());
        }
        if (req.reasoningEffort() != null && !req.reasoningEffort().isBlank()) {
            pyPayload.put("reasoning_effort", req.reasoningEffort().trim().toLowerCase(Locale.ROOT));
        }
        pyPayload.put("chat_provider", buildChatProviderMap(chatRuntime));
        if (embRuntime != null) {
            pyPayload.put("embedding_provider", buildEmbeddingProviderMap(embRuntime));
        }

        long startNanos = System.nanoTime();
        JsonNode pyResp;
        try {
            pyResp = aiPythonClient.postInternalJson(
                    "/internal/v1/exam/regenerate-one",
                    pyPayload,
                    Duration.ofSeconds(90)
            );
            int latencyMs = pyResp.path("latency_ms").asInt((int) ((System.nanoTime() - startNanos) / 1_000_000L));
            JsonNode usage = pyResp.path("usage");
            aiProviderService.recordCallLog(
                    currentUser.userId(),
                    chatRuntime.config(),
                    "EXAM_GEN",
                    usage.path("prompt_tokens").asInt(0),
                    usage.path("completion_tokens").asInt(0),
                    usage.path("total_tokens").asInt(0),
                    latencyMs,
                    "SUCCESS",
                    null
            );
        } catch (Exception ex) {
            int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
            aiProviderService.recordCallLog(
                    currentUser.userId(),
                    chatRuntime.config(),
                    "EXAM_GEN",
                    0, 0, 0,
                    latencyMs,
                    "FAILED",
                    ex.getMessage()
            );
            throw ex;
        }

        ExamPaperQuestion regenerated = fromPythonGeneratedQuestion(pyResp.path("question"));
        question.setBankQuestionId(null);
        question.setDifficulty(regenerated.getDifficulty());
        question.setScore(regenerated.getScore());
        question.setStem(regenerated.getStem());
        question.setOptionsJson(regenerated.getOptionsJson());
        question.setStandardAnswerJson(regenerated.getStandardAnswerJson());
        question.setAnalysis(regenerated.getAnalysis());
        question.setScoringRubricJson(regenerated.getScoringRubricJson());
        question.setKnowledgeNodeIdsJson(regenerated.getKnowledgeNodeIdsJson());
        question.setSourceAnchorsJson(regenerated.getSourceAnchorsJson());
        question.setSourceOrigin("AI_GENERATED");
        question.setConsistencyStatus(regenerated.getConsistencyStatus());
        question.setConsistencyNotes(regenerated.getConsistencyNotes());
        paperQuestionMapper.updateById(question);

        recalculatePaperTotals(paper);
        return toPreviewQuestion(paperQuestionMapper.selectById(questionId));
    }

    @Transactional
    public void deleteQuestion(AuthenticatedUser currentUser, Long paperId, Long questionId) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        ExamPaperQuestion target = requirePaperQuestion(paper.getId(), questionId);
        List<ExamPaperQuestion> all = paperQuestionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .eq(ExamPaperQuestion::getPaperId, paperId)
                        .orderByAsc(ExamPaperQuestion::getOrderNo)
        );
        if (all.size() <= 1) {
            throw BusinessException.badRequest(40076, "试卷至少需要保留 1 道题目");
        }
        paperQuestionMapper.deleteById(target.getId());

        int order = 1;
        for (ExamPaperQuestion q : all) {
            if (!q.getId().equals(target.getId())) {
                q.setOrderNo(order++);
                paperQuestionMapper.updateById(q);
            }
        }
        recalculatePaperTotals(paper);
    }

    /**
     * 考前审核确认发布试卷：自动将审核保留的 AI 新题沉淀至知识库级可复用题库（REQ-004 2.7 / ADR-008）。
     */
    @Transactional
    public ExamDtos.PublishPaperResponse publishPaper(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        List<ExamPaperQuestion> questions = paperQuestionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .eq(ExamPaperQuestion::getPaperId, paperId)
                        .orderByAsc(ExamPaperQuestion::getOrderNo)
        );
        if (questions.isEmpty()) {
            throw BusinessException.badRequest(40077, "试卷暂无题目，无法审核发布");
        }

        int newlyArchived = 0;
        // 工作组统考（GROUP）不自动沉淀至共享题库，防止考前/答题中成员通过题库接口提前获取统考答案
        boolean autoArchiveToBank = !"GROUP".equalsIgnoreCase(paper.getExamScope());
        int totalLinked = 0;
        for (ExamPaperQuestion q : questions) {
            if (autoArchiveToBank && q.getBankQuestionId() == null) {
                KbQuestionBank bankItem = new KbQuestionBank();
                bankItem.setKbId(paper.getKbId());
                bankItem.setOwnerUserId(currentUser.userId());
                bankItem.setQuestionType(q.getQuestionType());
                bankItem.setDifficulty(q.getDifficulty());
                bankItem.setStem(q.getStem());
                bankItem.setOptionsJson(q.getOptionsJson());
                bankItem.setStandardAnswerJson(q.getStandardAnswerJson());
                bankItem.setAnalysis(q.getAnalysis());
                bankItem.setScoringRubricJson(q.getScoringRubricJson());
                bankItem.setDefaultScore(q.getScore());
                bankItem.setKnowledgeNodeIdsJson(q.getKnowledgeNodeIdsJson());
                bankItem.setSourceAnchorsJson(q.getSourceAnchorsJson());
                bankItem.setQualityStatus("USER_EDITED".equals(q.getSourceOrigin()) ? "USER_EDITED" : "VALIDATED");
                bankItem.setConsistencyWarningsJson(
                        q.getConsistencyNotes() != null ? writeJson(List.of(q.getConsistencyNotes())) : null
                );
                bankItem.setUsageCount(1);
                questionBankMapper.insert(bankItem);

                q.setBankQuestionId(bankItem.getId());
                paperQuestionMapper.updateById(q);
                newlyArchived++;
            }
            if (q.getBankQuestionId() != null) {
                totalLinked++;
            }
        }

        paper.setStatus("PUBLISHED");
        paperMapper.updateById(paper);
        ExamPaper published = paperMapper.selectById(paperId);
        Map<Long, String> kbNames = resolveKbNames(parsePaperKbIds(published));
        return new ExamDtos.PublishPaperResponse(
                toPaperSummary(published, kbNames),
                newlyArchived,
                totalLinked
        );
    }

    /**
     * 管理员/出卷人手动公布工作组统考答案与解析（解锁 MANUAL 策略并同步已交卷答卷快照策略）。
     */
    @Transactional
    public Map<String, Object> releasePaperAnswers(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = paperMapper.selectById(paperId);
        if (paper == null) {
            throw BusinessException.notFound(40440, "试卷不存在");
        }
        boolean canRelease = currentUser.userId().equals(paper.getUserId())
                || "ADMIN".equalsIgnoreCase(currentUser.role());
        if (!canRelease && "GROUP".equalsIgnoreCase(paper.getExamScope()) && paper.getTargetGroupId() != null
                && workgroupMemberMapper != null) {
            WorkgroupMember member = workgroupMemberMapper.selectOne(
                    new LambdaQueryWrapper<WorkgroupMember>()
                            .eq(WorkgroupMember::getGroupId, paper.getTargetGroupId())
                            .eq(WorkgroupMember::getUserId, currentUser.userId())
                            .last("LIMIT 1")
            );
            if (member != null) {
                String role = member.getRole() != null ? member.getRole().toUpperCase(Locale.ROOT) : "";
                canRelease = "OWNER".equals(role) || "ADMIN".equals(role);
            }
        }
        if (!canRelease) {
            throw BusinessException.forbidden(40345, "仅试卷创建者或工作组管理员可手动公布考试答案与解析");
        }

        paper.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");
        paperMapper.updateById(paper);

        int unlockedAttempts = 0;
        if (examAttemptMapper != null) {
            List<ExamAttempt> lockedAttempts = examAttemptMapper.selectList(
                    new LambdaQueryWrapper<ExamAttempt>()
                            .eq(ExamAttempt::getPaperId, paperId)
                            .eq(ExamAttempt::getAnswerReleasePolicy, "MANUAL")
            );
            for (ExamAttempt attempt : lockedAttempts) {
                attempt.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");
                examAttemptMapper.updateById(attempt);
                unlockedAttempts++;
            }
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("paperId", String.valueOf(paperId));
        res.put("answerReleasePolicy", "IMMEDIATE_AFTER_SUBMIT");
        res.put("unlockedAttempts", unlockedAttempts);
        return res;
    }

    @Transactional
    public void deletePaper(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = requireOwnedPaper(currentUser, paperId);
        paperMapper.deleteById(paper.getId());
    }

    public List<ExamDtos.BankQuestionResponse> listBankQuestions(
            AuthenticatedUser currentUser,
            Long kbId,
            String questionType,
            String difficulty,
            String keyword
    ) {
        if (kbId != null) {
            knowledgeBaseService.requireReadableKb(currentUser, kbId);
        }
        LambdaQueryWrapper<KbQuestionBank> query = new LambdaQueryWrapper<KbQuestionBank>()
                .orderByDesc(KbQuestionBank::getUpdatedAt)
                .orderByDesc(KbQuestionBank::getId);
        if (kbId != null) {
            // 指定知识库已通过 requireReadableKb 鉴权，共享成员可共同浏览该库题库
            query.eq(KbQuestionBank::getKbId, kbId);
        } else {
            query.eq(KbQuestionBank::getOwnerUserId, currentUser.userId());
        }
        if (questionType != null && !questionType.isBlank() && !"ALL".equalsIgnoreCase(questionType)) {
            query.eq(KbQuestionBank::getQuestionType, questionType.trim().toUpperCase(Locale.ROOT));
        }
        if (difficulty != null && !difficulty.isBlank() && !"ALL".equalsIgnoreCase(difficulty)) {
            query.eq(KbQuestionBank::getDifficulty, difficulty.trim().toUpperCase(Locale.ROOT));
        }

        List<KbQuestionBank> list = questionBankMapper.selectList(query);
        if (kbId != null && !list.isEmpty()) {
            // 纵深防泄题：对非出卷人/非组管理员，隐藏当前仍处于未公开答案期的工作组统考所引用的题库原题
            Set<Long> shieldedBankIds = resolveShieldedGroupExamBankIds(currentUser, kbId);
            if (!shieldedBankIds.isEmpty()) {
                list = list.stream()
                        .filter(b -> !shieldedBankIds.contains(b.getId()))
                        .toList();
            }
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            list = list.stream()
                    .filter(b -> (b.getStem() != null && b.getStem().toLowerCase(Locale.ROOT).contains(kw))
                            || (b.getAnalysis() != null && b.getAnalysis().toLowerCase(Locale.ROOT).contains(kw)))
                    .toList();
        }
        Map<Long, String> kbNames = resolveKbNames(list.stream().map(KbQuestionBank::getKbId).toList());
        return list.stream().map(b -> toBankQuestionResponse(b, kbNames.get(b.getKbId()))).toList();
    }

    private Set<Long> resolveShieldedGroupExamBankIds(AuthenticatedUser currentUser, Long kbId) {
        if ("ADMIN".equalsIgnoreCase(currentUser.role())) {
            return Collections.emptySet();
        }
        List<ExamPaper> groupPapers = paperMapper.selectList(
                new LambdaQueryWrapper<ExamPaper>()
                        .eq(ExamPaper::getKbId, kbId)
                        .eq(ExamPaper::getExamScope, "GROUP")
                        .eq(ExamPaper::getStatus, "PUBLISHED")
        );
        if (groupPapers == null || groupPapers.isEmpty()) {
            return Collections.emptySet();
        }
        LocalDateTime now = LocalDateTime.now();
        List<Long> lockedPaperIds = new ArrayList<>();
        for (ExamPaper p : groupPapers) {
            if (currentUser.userId().equals(p.getUserId())) {
                continue;
            }
            String policy = p.getAnswerReleasePolicy();
            boolean isAnswerLocked = "MANUAL".equalsIgnoreCase(policy)
                    || ("AFTER_DEADLINE".equalsIgnoreCase(policy) && p.getDeadlineAt() != null && now.isBefore(p.getDeadlineAt()));
            if (!isAnswerLocked) {
                continue;
            }
            boolean isGroupAdmin = false;
            if (p.getTargetGroupId() != null && workgroupMemberMapper != null) {
                WorkgroupMember member = workgroupMemberMapper.selectOne(
                        new LambdaQueryWrapper<WorkgroupMember>()
                                .eq(WorkgroupMember::getGroupId, p.getTargetGroupId())
                                .eq(WorkgroupMember::getUserId, currentUser.userId())
                                .last("LIMIT 1")
                );
                if (member != null) {
                    String role = member.getRole() != null ? member.getRole().toUpperCase(Locale.ROOT) : "";
                    isGroupAdmin = "OWNER".equals(role) || "ADMIN".equals(role);
                }
            }
            if (!isGroupAdmin) {
                lockedPaperIds.add(p.getId());
            }
        }
        if (lockedPaperIds.isEmpty()) {
            return Collections.emptySet();
        }
        List<ExamPaperQuestion> linked = paperQuestionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .in(ExamPaperQuestion::getPaperId, lockedPaperIds)
                        .isNotNull(ExamPaperQuestion::getBankQuestionId)
        );
        Set<Long> shielded = new HashSet<>();
        for (ExamPaperQuestion q : linked) {
            if (q.getBankQuestionId() != null) {
                shielded.add(q.getBankQuestionId());
            }
        }
        return shielded;
    }

    @Transactional
    public void deleteBankQuestion(AuthenticatedUser currentUser, Long bankQuestionId) {
        KbQuestionBank item = questionBankMapper.selectById(bankQuestionId);
        if (item == null) {
            throw BusinessException.notFound(40442, "题库题目不存在");
        }
        if (!currentUser.userId().equals(item.getOwnerUserId())) {
            throw BusinessException.forbidden(40342, "无权删除他人的题库题目");
        }
        questionBankMapper.deleteById(item.getId());
    }

    // ==================== 内部辅助方法 ====================

    public ExamPaper requireOwnedPaper(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = paperMapper.selectById(paperId);
        if (paper == null) {
            throw BusinessException.notFound(40440, "试卷不存在");
        }
        if (!currentUser.userId().equals(paper.getUserId())) {
            throw BusinessException.forbidden(40340, "无权访问或操作他人的试卷");
        }
        return paper;
    }

    private ExamPaperQuestion requirePaperQuestion(Long paperId, Long questionId) {
        ExamPaperQuestion q = paperQuestionMapper.selectById(questionId);
        if (q == null || !paperId.equals(q.getPaperId())) {
            throw BusinessException.notFound(40441, "试卷中不存在该题目");
        }
        return q;
    }

    private void recalculatePaperTotals(ExamPaper paper) {
        List<ExamPaperQuestion> remaining = paperQuestionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .eq(ExamPaperQuestion::getPaperId, paper.getId())
                        .orderByAsc(ExamPaperQuestion::getSectionNo)
                        .orderByAsc(ExamPaperQuestion::getOrderNo)
        );
        BigDecimal sum = BigDecimal.ZERO;
        for (ExamPaperQuestion q : remaining) {
            if (q.getScore() != null) {
                sum = sum.add(q.getScore());
            }
        }
        Map<Integer, ExamDtos.PaperSectionDto> prevMap = new LinkedHashMap<>();
        for (ExamDtos.PaperSectionDto sec : parseLayoutSections(paper.getLayoutJson())) {
            prevMap.put(sec.sectionNo(), sec);
        }
        paper.setLayoutJson(writeJson(rebuildSectionSummary(remaining, prevMap)));
        paper.setTotalScore(sum.setScale(1, RoundingMode.HALF_UP));
        paper.setQuestionCount(remaining.size());
        paperMapper.updateById(paper);
    }

    private List<KbQuestionBank> pickFromQuestionBank(
            List<Long> kbIds,
            Long userId,
            String questionType,
            String difficulty,
            List<Long> preferredNodeIds,
            Set<Long> excludeIds,
            int limit
    ) {
        List<KbQuestionBank> candidates = questionBankMapper.selectList(
                new LambdaQueryWrapper<KbQuestionBank>()
                        .in(KbQuestionBank::getKbId, kbIds)
                        .eq(KbQuestionBank::getQuestionType, questionType)
                        .eq(KbQuestionBank::getDifficulty, difficulty)
                        .orderByAsc(KbQuestionBank::getUsageCount)
                        .orderByDesc(KbQuestionBank::getCreatedAt)
        );
        List<KbQuestionBank> filtered = new ArrayList<>();
        for (KbQuestionBank item : candidates) {
            if (excludeIds.contains(item.getId())) {
                continue;
            }
            if (!preferredNodeIds.isEmpty()) {
                List<String> itemNodes = parseStringList(item.getKnowledgeNodeIdsJson());
                boolean overlap = itemNodes.stream().anyMatch(nid -> preferredNodeIds.contains(parseOptionalId(nid)));
                if (overlap) {
                    filtered.add(item);
                }
            } else {
                filtered.add(item);
            }
        }
        // 若按节点筛选后不足，放宽至同知识库同题型难度补充
        if (filtered.size() < limit && !preferredNodeIds.isEmpty()) {
            Set<Long> already = new HashSet<>(excludeIds);
            filtered.forEach(f -> already.add(f.getId()));
            for (KbQuestionBank item : candidates) {
                if (!already.contains(item.getId())) {
                    filtered.add(item);
                    already.add(item.getId());
                }
                if (filtered.size() >= limit) {
                    break;
                }
            }
        }
        Collections.shuffle(filtered);
        return filtered.size() <= limit ? filtered : filtered.subList(0, limit);
    }

    private ExamPaperQuestion fromBankQuestion(KbQuestionBank bq, double targetScore) {
        ExamPaperQuestion q = new ExamPaperQuestion();
        q.setBankQuestionId(bq.getId());
        q.setQuestionType(bq.getQuestionType());
        q.setDifficulty(bq.getDifficulty());
        q.setScore(BigDecimal.valueOf(targetScore).setScale(1, RoundingMode.HALF_UP));
        q.setStem(bq.getStem());
        q.setOptionsJson(bq.getOptionsJson());
        q.setStandardAnswerJson(bq.getStandardAnswerJson());
        q.setAnalysis(bq.getAnalysis());
        q.setScoringRubricJson(bq.getScoringRubricJson());
        q.setKnowledgeNodeIdsJson(bq.getKnowledgeNodeIdsJson());
        q.setSourceAnchorsJson(bq.getSourceAnchorsJson());
        q.setSourceOrigin("QUESTION_BANK");
        q.setConsistencyStatus("PASSED");
        q.setConsistencyNotes("从知识库已审核题库中抽取复用");
        return q;
    }

    private ExamPaperQuestion fromPythonGeneratedQuestion(JsonNode qn) {
        ExamPaperQuestion q = new ExamPaperQuestion();
        q.setSectionNo(qn.path("section_no").asInt(1));
        q.setQuestionType(qn.path("question_type").asText("SINGLE_CHOICE"));
        q.setDifficulty(qn.path("difficulty").asText("MEDIUM"));
        q.setScore(BigDecimal.valueOf(roundScore(qn.path("score").asDouble(5.0))).setScale(1, RoundingMode.HALF_UP));
        q.setStem(qn.path("stem").asText(""));
        q.setOptionsJson(writeJsonNode(qn.get("options"), "[]"));
        q.setStandardAnswerJson(writeJsonNode(qn.get("standard_answer"), "\"\""));
        q.setAnalysis(qn.path("analysis").asText(""));
        q.setScoringRubricJson(writeJsonNode(qn.get("scoring_rubric"), "[]"));
        q.setKnowledgeNodeIdsJson(writeJsonNode(qn.get("knowledge_node_ids"), "[]"));
        q.setSourceAnchorsJson(writeJsonNode(qn.get("source_anchors"), "[]"));
        q.setSourceOrigin("AI_GENERATED");
        q.setConsistencyStatus(qn.path("consistency_status").asText("PASSED"));
        String notes = qn.path("consistency_notes").asText("");
        q.setConsistencyNotes(notes.length() > 480 ? notes.substring(0, 480) : notes);
        return q;
    }

    private List<KbNode> loadOwnedNodes(List<Long> kbIds, List<Long> nodeIds) {
        if (nodeIds.isEmpty() || kbIds.isEmpty()) {
            return new ArrayList<>();
        }
        Set<Long> allowedKbs = new HashSet<>(kbIds);
        List<KbNode> found = kbNodeMapper.selectBatchIds(nodeIds);
        List<KbNode> valid = new ArrayList<>();
        for (KbNode node : found) {
            if (allowedKbs.contains(node.getKbId())) {
                valid.add(node);
            }
        }
        return valid;
    }

    private List<Map<String, Object>> buildNodeContextList(List<KbNode> nodes) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (KbNode node : nodes) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("node_id", String.valueOf(node.getId()));
            m.put("title", node.getTitle() != null ? node.getTitle() : "");
            m.put("summary", node.getSummary() != null ? node.getSummary() : "");
            m.put("content_markdown", node.getContentMarkdown() != null ? node.getContentMarkdown() : "");
            List<Map<String, Object>> anchors = new ArrayList<>();
            for (KnowledgeBaseDtos.SourceAnchorDto a : knowledgeBaseService.parseSourceAnchors(node.getSourceAnchorsJson())) {
                Map<String, Object> am = new LinkedHashMap<>();
                am.put("file_id", a.fileId());
                am.put("filename", a.filename());
                am.put("page_no", a.pageNo());
                am.put("location_label", a.locationLabel());
                anchors.add(am);
            }
            m.put("source_anchors", anchors);
            list.add(m);
        }
        return list;
    }

    private AiProviderService.ResolvedProviderRuntime resolveChatProvider(
            AuthenticatedUser currentUser,
            Long preferredProviderId
    ) {
        if (preferredProviderId != null) {
            return aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", preferredProviderId, "EXAM_GEN");
        }
        try {
            return aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", null, "EXAM_GEN");
        } catch (BusinessException ex) {
            if (ex.getCode() == 40410) {
                return aiProviderService.resolveRuntimeProvider(currentUser, "REASONING", null, "EXAM_GEN");
            }
            throw ex;
        }
    }

    private AiProviderService.ResolvedProviderRuntime tryResolveEmbeddingProvider(AuthenticatedUser currentUser) {
        try {
            return aiProviderService.resolveRuntimeProvider(currentUser, "EMBEDDING", null, "EXAM_EMBED");
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<String, Object> buildChatProviderMap(AiProviderService.ResolvedProviderRuntime rt) {
        AiProviderConfig cfg = rt.config();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("litellm_model", rt.litellmModel());
        map.put("api_base", cfg.getBaseUrl());
        map.put("api_key", rt.decryptedApiKey());
        map.put("supports_reasoning_effort", Integer.valueOf(1).equals(cfg.getSupportsReasoningEffort()));
        return map;
    }

    private Map<String, Object> buildEmbeddingProviderMap(AiProviderService.ResolvedProviderRuntime rt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("litellm_model", rt.litellmModel());
        map.put("api_base", rt.config().getBaseUrl());
        map.put("api_key", rt.decryptedApiKey());
        return map;
    }

    private ExamDtos.PaperSummaryResponse toPaperSummary(ExamPaper p, Map<Long, String> kbNamesMap) {
        List<Long> kbIdList = parsePaperKbIds(p);
        List<String> kbIdStrs = kbIdList.stream().map(String::valueOf).toList();
        List<String> kbNameList = kbIdList.stream()
                .map(id -> kbNamesMap.getOrDefault(id, "课程知识库"))
                .toList();
        String primaryName = kbNameList.isEmpty() ? kbNamesMap.get(p.getKbId()) : String.join(" / ", kbNameList);
        return new ExamDtos.PaperSummaryResponse(
                String.valueOf(p.getId()),
                String.valueOf(p.getKbId()),
                primaryName,
                kbIdStrs,
                kbNameList,
                p.getTemplateId() != null ? String.valueOf(p.getTemplateId()) : null,
                p.getTitle(),
                p.getDescription(),
                p.getStatus(),
                p.getGenerationMode(),
                p.getMultiChoicePolicy(),
                p.getTotalScore() != null ? p.getTotalScore().doubleValue() : 0.0,
                p.getQuestionCount() != null ? p.getQuestionCount() : 0,
                parseLayoutSections(p.getLayoutJson()),
                p.getOpenAt(),
                p.getDeadlineAt(),
                p.getDurationMinutes() != null ? p.getDurationMinutes() : 60,
                p.getExamScope(),
                p.getAnswerReleasePolicy(),
                p.getCreatedAt(),
                p.getUpdatedAt()
        );
    }

    private ExamDtos.PreviewQuestionResponse toPreviewQuestion(ExamPaperQuestion q) {
        return new ExamDtos.PreviewQuestionResponse(
                String.valueOf(q.getId()),
                String.valueOf(q.getPaperId()),
                q.getBankQuestionId() != null ? String.valueOf(q.getBankQuestionId()) : null,
                q.getOrderNo() != null ? q.getOrderNo() : 1,
                q.getSectionNo() != null ? q.getSectionNo() : 1,
                q.getQuestionType(),
                q.getDifficulty(),
                q.getScore() != null ? q.getScore().doubleValue() : 0.0,
                q.getStem(),
                parseOptions(q.getOptionsJson()),
                parseJsonObject(q.getStandardAnswerJson()),
                q.getAnalysis(),
                parseRubric(q.getScoringRubricJson()),
                parseStringList(q.getKnowledgeNodeIdsJson()),
                parseQuestionAnchors(q.getSourceAnchorsJson()),
                q.getSourceOrigin(),
                q.getConsistencyStatus(),
                q.getConsistencyNotes()
        );
    }

    private ExamDtos.BankQuestionResponse toBankQuestionResponse(KbQuestionBank b, String kbName) {
        return new ExamDtos.BankQuestionResponse(
                String.valueOf(b.getId()),
                String.valueOf(b.getKbId()),
                kbName,
                b.getQuestionType(),
                b.getDifficulty(),
                b.getDefaultScore() != null ? b.getDefaultScore().doubleValue() : 5.0,
                b.getStem(),
                parseOptions(b.getOptionsJson()),
                parseJsonObject(b.getStandardAnswerJson()),
                b.getAnalysis(),
                parseRubric(b.getScoringRubricJson()),
                parseStringList(b.getKnowledgeNodeIdsJson()),
                parseQuestionAnchors(b.getSourceAnchorsJson()),
                b.getQualityStatus(),
                b.getUsageCount() != null ? b.getUsageCount() : 0,
                b.getCreatedAt()
        );
    }

    private Map<Long, String> resolveKbNames(List<Long> kbIds) {
        Set<Long> unique = new HashSet<>();
        for (Long id : kbIds) {
            if (id != null) unique.add(id);
        }
        if (unique.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>();
        for (KnowledgeBase kb : knowledgeBaseMapper.selectBatchIds(unique)) {
            map.put(kb.getId(), kb.getName());
        }
        return map;
    }

    private List<String> extractSelectedNodeIdsFromConfig(String configJson) {
        if (configJson == null || configJson.isBlank()) return List.of();
        try {
            JsonNode root = objectMapper.readTree(configJson);
            JsonNode arr = root.get("kbNodeIds");
            if (arr != null && arr.isArray()) {
                List<String> out = new ArrayList<>();
                for (JsonNode n : arr) {
                    if (!n.asText("").isBlank()) out.add(n.asText());
                }
                return out;
            }
        } catch (Exception ignored) {
            // ignore
        }
        return List.of();
    }

    private List<ExamDtos.QuestionOptionDto> parseOptions(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private List<ExamDtos.RubricPointDto> parseRubric(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private List<ExamDtos.QuestionSourceAnchorDto> parseQuestionAnchors(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            JsonNode arr = objectMapper.readTree(json);
            if (!arr.isArray()) return List.of();
            List<ExamDtos.QuestionSourceAnchorDto> out = new ArrayList<>();
            for (JsonNode n : arr) {
                out.add(new ExamDtos.QuestionSourceAnchorDto(
                        n.path("file_id").asText(n.path("fileId").asText("")),
                        n.path("filename").asText("未知文档"),
                        n.has("page_no") && !n.get("page_no").isNull()
                                ? n.get("page_no").asInt()
                                : (n.has("pageNo") && !n.get("pageNo").isNull() ? n.get("pageNo").asInt() : null),
                        n.path("location_label").asText(n.path("locationLabel").asText("")),
                        n.path("section_title").asText(n.path("sectionTitle").asText("")),
                        n.path("snippet").asText("")
                ));
            }
            return out;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private Object parseJsonObject(String json) {
        if (json == null || json.isBlank()) return "";
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception ignored) {
            return json;
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("JSON 序列化失败", ex);
        }
    }

    private String writeJsonNode(JsonNode node, String fallback) {
        if (node == null || node.isNull()) return fallback;
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private String normalizeEnum(String raw, Set<String> allowed, String defaultVal, String errMsg) {
        if (raw == null || raw.isBlank()) {
            if (defaultVal != null) return defaultVal;
            throw BusinessException.badRequest(40078, errMsg);
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(upper)) {
            throw BusinessException.badRequest(40078, errMsg);
        }
        return upper;
    }

    private Long parseRequiredId(String raw, String errMsg) {
        Long id = parseOptionalId(raw);
        if (id == null) {
            throw BusinessException.badRequest(40079, errMsg);
        }
        return id;
    }

    private Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw BusinessException.badRequest(40079, "无效的 ID 参数：" + raw);
        }
    }

    private List<Long> parseIdList(List<String> rawList) {
        if (rawList == null || rawList.isEmpty()) return List.of();
        List<Long> ids = new ArrayList<>();
        for (String s : rawList) {
            Long id = parseOptionalId(s);
            if (id != null) ids.add(id);
        }
        return ids;
    }

    private double roundScore(Double val) {
        if (val == null || Double.isNaN(val) || Double.isInfinite(val)) return 0.0;
        return Math.round(val * 10.0) / 10.0;
    }

    private List<Long> resolveRequestedKbIds(ExamDtos.GenerateExamRequest req) {
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        if (req.kbIds() != null) {
            for (String raw : req.kbIds()) {
                Long id = parseOptionalId(raw);
                if (id != null) set.add(id);
            }
        }
        Long single = parseOptionalId(req.kbId());
        if (single != null) {
            if (set.isEmpty()) {
                set.add(single);
            } else {
                set.add(single);
            }
        }
        if (set.isEmpty()) {
            throw BusinessException.badRequest(40079, "请至少选择一个关联课程知识库");
        }
        if (set.size() > 8) {
            throw BusinessException.badRequest(40079, "单次联合组卷最多同时选择 8 个知识库");
        }
        return new ArrayList<>(set);
    }

    private List<Long> parsePaperKbIds(ExamPaper p) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        if (p.getKbIdsJson() != null && !p.getKbIdsJson().isBlank()) {
            for (String s : parseStringList(p.getKbIdsJson())) {
                Long id = parseOptionalId(s);
                if (id != null) ids.add(id);
            }
        }
        if (ids.isEmpty() && p.getKbId() != null) {
            ids.add(p.getKbId());
        }
        return new ArrayList<>(ids);
    }

    private List<ExamDtos.PaperSectionDto> parseLayoutSections(String layoutJson) {
        if (layoutJson == null || layoutJson.isBlank()) return List.of();
        try {
            return objectMapper.readValue(layoutJson, new TypeReference<>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private List<ExamDtos.PaperSectionDto> resolvePaperSections(ExamPaper paper, List<ExamPaperQuestion> questions) {
        List<ExamDtos.PaperSectionDto> stored = parseLayoutSections(paper.getLayoutJson());
        Map<Integer, ExamDtos.PaperSectionDto> map = new LinkedHashMap<>();
        for (ExamDtos.PaperSectionDto sec : stored) {
            map.put(sec.sectionNo(), sec);
        }
        return rebuildSectionSummary(questions, map);
    }

    private List<ExamDtos.PaperSectionDto> rebuildSectionSummary(
            List<ExamPaperQuestion> questions,
            Map<Integer, ExamDtos.PaperSectionDto> declared
    ) {
        Map<Integer, List<ExamPaperQuestion>> grouped = new LinkedHashMap<>();
        for (ExamPaperQuestion q : questions) {
            int secNo = (q.getSectionNo() != null && q.getSectionNo() >= 1) ? q.getSectionNo() : 1;
            grouped.computeIfAbsent(secNo, k -> new ArrayList<>()).add(q);
        }
        List<ExamDtos.PaperSectionDto> out = new ArrayList<>();
        for (Map.Entry<Integer, List<ExamPaperQuestion>> entry : grouped.entrySet()) {
            int secNo = entry.getKey();
            List<ExamPaperQuestion> list = entry.getValue();
            double sum = list.stream()
                    .mapToDouble(q -> q.getScore() != null ? q.getScore().doubleValue() : 0.0)
                    .sum();
            ExamDtos.PaperSectionDto meta = declared.get(secNo);
            String qType = meta != null && meta.questionType() != null && !meta.questionType().isBlank()
                    ? meta.questionType()
                    : list.get(0).getQuestionType();
            String title = meta != null && meta.title() != null && !meta.title().isBlank()
                    ? meta.title()
                    : defaultSectionTitle(secNo, qType);
            String desc = meta != null && meta.description() != null ? meta.description() : "";
            out.add(new ExamDtos.PaperSectionDto(
                    secNo, title, desc, qType, roundScore(sum), list.size()
            ));
        }
        return out;
    }

    private static String defaultSectionTitle(int sectionNo, String qType) {
        String cn = (sectionNo >= 1 && sectionNo <= CN_SECTION_NUMS.length)
                ? CN_SECTION_NUMS[sectionNo - 1]
                : String.valueOf(sectionNo);
        String label = switch (qType != null ? qType.toUpperCase(Locale.ROOT) : "") {
            case "SINGLE_CHOICE" -> "单项选择题";
            case "MULTI_CHOICE" -> "多项选择题";
            case "TRUE_FALSE" -> "判断题";
            case "FILL_BLANK" -> "填空题";
            case "SHORT_ANSWER" -> "简答题";
            case "CALCULATION" -> "计算与推导题";
            case "COMPREHENSIVE" -> "综合分析题";
            case "PROGRAMMING" -> "编程与算法设计题";
            default -> "综合试题";
        };
        return cn + "、" + label;
    }

    private TaskDtos.TaskResponse toExportTaskResponse(AsyncTask task, String kbName, String filename) {
        Map<String, Object> result = Collections.emptyMap();
        if (task.getResultJson() != null && !task.getResultJson().isBlank()) {
            try {
                result = objectMapper.readValue(task.getResultJson(), new TypeReference<>() {});
            } catch (Exception ignored) {
                // ignore
            }
        }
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
                result,
                task.getErrorMessage(),
                task.getCreatedAt(),
                task.getUpdatedAt()
        );
    }
}
