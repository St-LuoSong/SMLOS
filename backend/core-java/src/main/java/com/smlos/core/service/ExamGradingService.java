package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamAttemptDtos;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.ExamGradingDtos;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamAttemptAnswer;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 客观题自动判分、主观题 AI 按评分点批改与权限隔离人工复核调分服务（TASK-012 / REQ-004 2.9）。
 * 严守 Single Writer（仅 Java 写 MySQL）与考前防答案泄露红线（IN_PROGRESS 严禁拉取报告）。
 */
@Service
public class ExamGradingService {

    private static final Logger log = LoggerFactory.getLogger(ExamGradingService.class);

    public static final Set<String> OBJECTIVE_TYPES = Set.of(
            "SINGLE_CHOICE", "MULTI_CHOICE", "TRUE_FALSE", "FILL_BLANK"
    );
    public static final Set<String> SUBJECTIVE_TYPES = Set.of(
            "SHORT_ANSWER", "CALCULATION", "COMPREHENSIVE", "PROGRAMMING"
    );

    private static final Set<String> TRUE_TOKENS = Set.of("TRUE", "T", "1", "正确", "对", "是", "√", "YES");
    private static final Set<String> FALSE_TOKENS = Set.of("FALSE", "F", "0", "错误", "错", "否", "×", "NO");

    private final ExamAttemptMapper attemptMapper;
    private final ExamAttemptAnswerMapper answerMapper;
    private final ExamPaperMapper paperMapper;
    private final AiProviderService aiProviderService;
    private final AiPythonClient aiPythonClient;
    private final MinioStorageService minioStorageService;
    private final MistakeBookService mistakeBookService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    public ExamGradingService(
            ExamAttemptMapper attemptMapper,
            ExamAttemptAnswerMapper answerMapper,
            ExamPaperMapper paperMapper,
            AiProviderService aiProviderService,
            AiPythonClient aiPythonClient,
            MinioStorageService minioStorageService,
            MistakeBookService mistakeBookService,
            ObjectMapper objectMapper
    ) {
        this.attemptMapper = attemptMapper;
        this.answerMapper = answerMapper;
        this.paperMapper = paperMapper;
        this.aiProviderService = aiProviderService;
        this.aiPythonClient = aiPythonClient;
        this.minioStorageService = minioStorageService;
        this.mistakeBookService = mistakeBookService;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行整卷批改：客观题程序容错判分 + 主观题（及可选填空语义复核）经 ai-python 按评分点批改。
     */
    @Transactional
    public ExamGradingDtos.AttemptGradingReportResponse gradeAttempt(
            AuthenticatedUser currentUser,
            Long attemptId,
            ExamGradingDtos.GradeAttemptRequest request
    ) {
        ExamAttempt attempt = requireViewPermission(currentUser, attemptId);
        if (ExamAttemptService.STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.badRequest(40050, "该答卷尚未交卷，请先提交试卷后再执行批改");
        }
        // P0-2: 工作组统考批改完成后，禁止普通考生重调 AI 批改覆盖管理员人工复核分数
        if ("GROUP".equalsIgnoreCase(attempt.getExamScope())
                && ExamAttemptService.STATUS_GRADED.equals(attempt.getStatus())
                && !canManualAdjust(currentUser, attempt)) {
            throw BusinessException.forbidden(40342, "工作组统考批改完成后仅允许出卷人或工作组管理员重新批改");
        }
        // P0-1: 工作组统考未达到答案公开策略时，禁止非管理员调用批改接口提前获取标准答案与解析
        requireAnswersReleased(currentUser, attempt);

        ExamAttemptDtos.PaperSnapshot snapshot = parseSnapshot(attempt.getPaperSnapshotJson());
        List<ExamAttemptAnswer> answers = listAnswersByAttempt(attempt.getId());
        Map<String, ExamAttemptAnswer> answerByQid = new LinkedHashMap<>();
        for (ExamAttemptAnswer a : answers) {
            answerByQid.put(String.valueOf(a.getQuestionId()), a);
        }

        boolean enableFillBlankAi = request == null || !Boolean.FALSE.equals(request.enableFillBlankAiReview());
        String multiPolicy = attempt.getMultiChoicePolicy() != null
                ? attempt.getMultiChoicePolicy()
                : (snapshot.multiChoicePolicy() != null ? snapshot.multiChoicePolicy() : "HALF_ON_PARTIAL");

        List<Map<String, Object>> aiGradeItems = new ArrayList<>();
        Map<String, ExamAttemptDtos.SnapshotQuestion> snapshotByQid = new LinkedHashMap<>();

        // Phase A: 客观题确定性自动判分 + 收集待 AI 批改题目
        for (ExamAttemptDtos.SnapshotQuestion sq : snapshot.questions()) {
            snapshotByQid.put(sq.questionId(), sq);
            ExamAttemptAnswer ans = answerByQid.get(sq.questionId());
            if (ans == null) continue;

            Object userAnswer = parseJsonAny(ans.getUserAnswerJson());
            String type = sq.questionType() != null ? sq.questionType().toUpperCase(Locale.ROOT) : "";

            if (OBJECTIVE_TYPES.contains(type)) {
                ObjectiveGradeResult objRes = gradeObjectiveQuestion(sq, userAnswer, multiPolicy);
                ans.setAutoScore(BigDecimal.valueOf(objRes.score()));
                ans.setFinalScore(BigDecimal.valueOf(objRes.score()));
                ans.setIsCorrect(objRes.isCorrect());
                ans.setNeedsManualReview(0);
                ans.setGradingDetailJson(toJson(objRes.detail()));
                answerMapper.updateById(ans);

                // 填空题存在非空未精确命中项且开启 AI 语义复核时，送入 ai-python 复核
                if ("FILL_BLANK".equals(type)
                        && enableFillBlankAi
                        && objRes.isCorrect() != 1
                        && Integer.valueOf(1).equals(ans.getIsAnswered())) {
                    aiGradeItems.add(buildAiGradeItem(sq, ans, userAnswer));
                }
            } else {
                aiGradeItems.add(buildAiGradeItem(sq, ans, userAnswer));
            }
        }

        // Phase B: 主观题 & 填空语义复核批量调用 ai-python
        if (!aiGradeItems.isEmpty()) {
            Long preferredProviderId = parseOptionalId(request != null ? request.providerId() : null);
            String reasoningEffort = request != null ? request.reasoningEffort() : null;
            runAiSubjectiveGrading(currentUser, aiGradeItems, snapshotByQid, answerByQid, preferredProviderId, reasoningEffort);
        }

        // Phase C: 汇总总分与复核状态，落库 exam_attempt（Single Writer）并自动归集错题本
        recomputeAttemptTotals(attempt, answers);
        attempt.setStatus(ExamAttemptService.STATUS_GRADED);
        attemptMapper.updateById(attempt);

        if (mistakeBookService != null && areAnswersReleasedForExaminee(attempt)) {
            mistakeBookService.syncFromGradedAttempt(attempt, snapshot, answers);
        }

        return buildReportResponse(currentUser, attempt, snapshot, answers);
    }

    /**
     * 获取交卷后的完整批改报告（含标准答案、解析、评分点命中与来源锚点）。
     * 红线校验：IN_PROGRESS 状态严格返回 403/40343，绝不泄露考前答案！
     */
    @Transactional
    public ExamGradingDtos.AttemptGradingReportResponse getAttemptReport(
            AuthenticatedUser currentUser,
            Long attemptId
    ) {
        ExamAttempt attempt = requireViewPermission(currentUser, attemptId);

        if (ExamAttemptService.STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.forbidden(40343, "尚未交卷，考前严禁查看标准答案、解析与批改报告");
        }

        // P0-1: M3 工作组统考答案公开策略统一校验（覆盖 AFTER_DEADLINE 与 MANUAL）
        requireAnswersReleased(currentUser, attempt);

        // 若刚刚交卷仍处于 PENDING 未批改，自动触发一次批改，保障即刻可看完整报告
        if (ExamAttemptService.STATUS_SUBMITTED.equals(attempt.getStatus())
                && ExamAttemptService.GRADING_PENDING.equals(attempt.getGradingStatus())) {
            return gradeAttempt(currentUser, attemptId, new ExamGradingDtos.GradeAttemptRequest(null, null, true));
        }

        ExamAttemptDtos.PaperSnapshot snapshot = parseSnapshot(attempt.getPaperSnapshotJson());
        List<ExamAttemptAnswer> answers = listAnswersByAttempt(attempt.getId());
        // 截止后首次查卷时幂等补同步错题本（避免此前管理员提前批改被延后同步）
        if (mistakeBookService != null
                && ExamAttemptService.STATUS_GRADED.equals(attempt.getStatus())
                && Objects.equals(attempt.getUserId(), currentUser.userId())
                && areAnswersReleasedForExaminee(attempt)) {
            mistakeBookService.syncFromGradedAttempt(attempt, snapshot, answers);
        }
        return buildReportResponse(currentUser, attempt, snapshot, answers);
    }

    /**
     * 人工复核手动调分（严格权限隔离 + 完整调分日志审计，REQ-004 2.9）。
     */
    @Transactional
    public ExamGradingDtos.AttemptGradingReportResponse adjustQuestionScore(
            AuthenticatedUser currentUser,
            Long attemptId,
            Long questionId,
            ExamGradingDtos.AdjustScoreRequest request
    ) {
        ExamAttempt attempt = attemptMapper.selectById(attemptId);
        if (attempt == null) {
            throw BusinessException.notFound(40441, "答题记录不存在");
        }
        if (ExamAttemptService.STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.badRequest(40051, "答卷尚未交卷，无法执行人工调分");
        }
        if (!canManualAdjust(currentUser, attempt)) {
            if ("GROUP".equalsIgnoreCase(attempt.getExamScope())) {
                throw BusinessException.forbidden(40342, "工作组统考仅允许出卷人或工作组管理员执行复核改分");
            }
            throw BusinessException.forbidden(40342, "无权对他人答卷执行人工调分");
        }

        List<ExamAttemptAnswer> answers = listAnswersByAttempt(attemptId);
        ExamAttemptAnswer target = null;
        for (ExamAttemptAnswer a : answers) {
            if (Objects.equals(a.getQuestionId(), questionId)) {
                target = a;
                break;
            }
        }
        if (target == null) {
            throw BusinessException.notFound(40441, "答卷中不存在该题目");
        }

        double maxScore = target.getMaxScore() != null ? target.getMaxScore().doubleValue() : 5.0;
        double newScore = roundHalf(request.finalScore());
        if (newScore < 0.0 || newScore > maxScore + 1e-6) {
            throw BusinessException.badRequest(40052, "调整后的分值必须在 0 到 " + maxScore + " 之间");
        }
        newScore = Math.min(maxScore, Math.max(0.0, newScore));

        double beforeScore = target.getFinalScore() != null ? target.getFinalScore().doubleValue() : 0.0;
        List<ExamGradingDtos.ManualAdjustLogDto> logs = new ArrayList<>(parseAdjustLogs(target.getManualAdjustLogJson()));
        String reason = request.reason() != null && !request.reason().isBlank()
                ? request.reason().trim()
                : "人工复核确认得分";
        logs.add(new ExamGradingDtos.ManualAdjustLogDto(
                String.valueOf(currentUser.userId()),
                currentUser.username(),
                beforeScore,
                newScore,
                reason,
                LocalDateTime.now()
        ));

        target.setFinalScore(BigDecimal.valueOf(newScore));
        target.setIsCorrect(scoreToCorrectness(newScore, maxScore));
        boolean markReviewed = !Boolean.FALSE.equals(request.markReviewed());
        if (markReviewed) {
            target.setNeedsManualReview(0);
        }
        target.setManualAdjustLogJson(toJson(logs));
        answerMapper.updateById(target);

        recomputeAttemptTotals(attempt, answers);
        attempt.setStatus(ExamAttemptService.STATUS_GRADED);
        attemptMapper.updateById(attempt);

        ExamAttemptDtos.PaperSnapshot snapshot = parseSnapshot(attempt.getPaperSnapshotJson());
        if (mistakeBookService != null && areAnswersReleasedForExaminee(attempt)) {
            mistakeBookService.syncFromGradedAttempt(attempt, snapshot, answers);
        }
        return buildReportResponse(currentUser, attempt, snapshot, answers);
    }

    // ==================== Objective Auto-Grading Engine ====================

    ObjectiveGradeResult gradeObjectiveQuestion(
            ExamAttemptDtos.SnapshotQuestion sq,
            Object userAnswer,
            String multiChoicePolicy
    ) {
        return evaluateObjective(sq, userAnswer, multiChoicePolicy);
    }

    public static ObjectiveGradeResult evaluateObjective(
            ExamAttemptDtos.SnapshotQuestion sq,
            Object userAnswer,
            String multiChoicePolicy
    ) {
        String type = sq.questionType() != null ? sq.questionType().toUpperCase(Locale.ROOT) : "";
        double maxScore = sq.score();

        if ("SINGLE_CHOICE".equals(type)) {
            String std = normalizeOptionKey(sq.standardAnswer());
            String usr = normalizeOptionKey(userAnswer);
            if (usr.isEmpty()) {
                return objectiveResult(0.0, 0, "AUTO_EXACT", "未作答，得 0 分。", "请巩固对应知识点并完整作答。");
            }
            if (std.equals(usr)) {
                return objectiveResult(maxScore, 1, "AUTO_EXACT", "无扣分，作答正确。", "单选题完全正确！");
            }
            return objectiveResult(0.0, 0, "AUTO_EXACT", "选择为 " + usr + "，正确答案为 " + std + "。", "建议结合解析辨析干扰选项。");
        }

        if ("TRUE_FALSE".equals(type)) {
            String std = normalizeBooleanToken(sq.standardAnswer());
            String usr = normalizeBooleanToken(userAnswer);
            if (usr.isEmpty()) {
                return objectiveResult(0.0, 0, "AUTO_EXACT", "未作答，得 0 分。", "请复习相关概念并重新判断。");
            }
            if (std.equals(usr)) {
                return objectiveResult(maxScore, 1, "AUTO_EXACT", "无扣分，判断正确。", "判断题完全正确！");
            }
            return objectiveResult(0.0, 0, "AUTO_EXACT", "判断有误，正确结论为 " + ("TRUE".equals(std) ? "正确" : "错误") + "。", "建议核对概念边界条件。");
        }

        if ("MULTI_CHOICE".equals(type)) {
            Set<String> stdSet = normalizeOptionSet(sq.standardAnswer());
            Set<String> usrSet = normalizeOptionSet(userAnswer);
            if (usrSet.isEmpty()) {
                return objectiveResult(0.0, 0, "AUTO_MULTI", "未作答，得 0 分。", "建议梳理多选题全部正确要点。");
            }
            if (stdSet.equals(usrSet)) {
                return objectiveResult(maxScore, 1, "AUTO_MULTI", "无扣分，多选全对。", "多选题完全正确！");
            }
            boolean hasWrong = false;
            for (String chosen : usrSet) {
                if (!stdSet.contains(chosen)) {
                    hasWrong = true;
                    break;
                }
            }
            if (!hasWrong && "HALF_ON_PARTIAL".equalsIgnoreCase(multiChoicePolicy)) {
                double half = roundHalf(maxScore * 0.5);
                return objectiveResult(
                        half,
                        2,
                        "AUTO_MULTI",
                        "漏选部分正确项（已选 " + String.join("、", usrSet) + "，标准答案 " + String.join("、", stdSet) + "），按策略得一半分。",
                        "方向正确但遗漏了部分要点，建议复盘漏选项。"
                );
            }
            String reason = hasWrong
                    ? "包含错选/多选项（已选 " + String.join("、", usrSet) + "，标准答案 " + String.join("、", stdSet) + "），得 0 分。"
                    : "当前试卷采用「仅全对得分」策略，漏选得 0 分。";
            return objectiveResult(0.0, 0, "AUTO_MULTI", reason, "请仔细核对每个选项的成立条件。");
        }

        // FILL_BLANK: 标准化精确匹配（忽略大小写、首尾空格、全半角标点）+ 同义答案表（| 分隔）
        List<String> stdBlanks = extractBlankList(sq.standardAnswer());
        List<String> usrBlanks = extractBlankList(userAnswer);
        int totalSlots = Math.max(1, stdBlanks.size());
        int matchedSlots = 0;
        List<String> hitPoints = new ArrayList<>();
        List<String> missingPoints = new ArrayList<>();

        for (int i = 0; i < totalSlots; i++) {
            String stdRaw = i < stdBlanks.size() ? stdBlanks.get(i) : "";
            String usrRaw = i < usrBlanks.size() ? usrBlanks.get(i) : "";
            String normUsr = normalizeFillBlankText(usrRaw);

            boolean matched = false;
            if (!normUsr.isEmpty()) {
                for (String synonym : stdRaw.split("\\|\\||\\||｜")) {
                    if (normUsr.equals(normalizeFillBlankText(synonym))) {
                        matched = true;
                        break;
                    }
                }
            }
            if (matched) {
                matchedSlots++;
                hitPoints.add("第 " + (i + 1) + " 空匹配正确（" + usrRaw.trim() + "）");
            } else {
                missingPoints.add("第 " + (i + 1) + " 空未匹配（填写：" + (usrRaw.isBlank() ? "空" : usrRaw.trim()) + "）");
            }
        }

        double score = matchedSlots == totalSlots
                ? maxScore
                : (matchedSlots == 0 ? 0.0 : roundHalf(maxScore * matchedSlots / totalSlots));
        int correctness = matchedSlots == totalSlots ? 1 : (matchedSlots > 0 ? 2 : 0);
        String deduction = correctness == 1
                ? "无扣分，所有空位均精确匹配。"
                : "精确匹配命中 " + matchedSlots + "/" + totalSlots + " 空。";
        ExamGradingDtos.GradingDetailDto detail = new ExamGradingDtos.GradingDetailDto(
                "AUTO_FILL_EXACT",
                1.0,
                List.of(),
                hitPoints,
                missingPoints,
                deduction,
                correctness == 1 ? "填空题完全正确！" : "建议核对专业术语拼写或查看标准同义表述。",
                null
        );
        return new ObjectiveGradeResult(score, correctness, detail);
    }

    // ==================== AI Subjective Grading Orchestration ====================

    private void runAiSubjectiveGrading(
            AuthenticatedUser currentUser,
            List<Map<String, Object>> aiItems,
            Map<String, ExamAttemptDtos.SnapshotQuestion> snapshotByQid,
            Map<String, ExamAttemptAnswer> answerByQid,
            Long preferredProviderId,
            String reasoningEffort
    ) {
        AiProviderService.ResolvedProviderRuntime chatRuntime = tryResolveChatProvider(currentUser, preferredProviderId);
        boolean hasHandwriting = aiItems.stream().anyMatch(m -> m.get("handwriting_image_key") != null);
        AiProviderService.ResolvedProviderRuntime visionRuntime = hasHandwriting ? tryResolveVisionProvider(currentUser) : null;

        Map<String, Object> pyPayload = new LinkedHashMap<>();
        pyPayload.put("items", aiItems);
        if (reasoningEffort != null && !reasoningEffort.isBlank()) {
            pyPayload.put("reasoning_effort", reasoningEffort.trim().toLowerCase(Locale.ROOT));
        }
        if (chatRuntime != null) {
            pyPayload.put("chat_provider", buildChatProviderMap(chatRuntime));
        }
        if (visionRuntime != null) {
            pyPayload.put("vision_provider", buildSimpleProviderMap(visionRuntime));
        }

        long startNanos = System.nanoTime();
        try {
            JsonNode pyResp = aiPythonClient.postInternalJson(
                    "/internal/v1/exam/grade-subjective",
                    pyPayload,
                    Duration.ofSeconds(130)
            );
            int latencyMs = pyResp.path("latency_ms").asInt((int) ((System.nanoTime() - startNanos) / 1_000_000L));
            JsonNode usage = pyResp.path("usage");
            if (chatRuntime != null && usage.path("total_tokens").asInt(0) > 0) {
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "EXAM_GRADE",
                        usage.path("prompt_tokens").asInt(0),
                        usage.path("completion_tokens").asInt(0),
                        usage.path("total_tokens").asInt(0),
                        latencyMs,
                        "SUCCESS",
                        null
                );
            }

            JsonNode resultsArr = pyResp.path("results");
            if (resultsArr.isArray()) {
                for (JsonNode r : resultsArr) {
                    applyPythonGradeResult(r, snapshotByQid, answerByQid);
                }
            }
        } catch (Exception ex) {
            log.warn("ai-python subjective grading call failed, applying safe Java fallback: {}", ex.getMessage());
            int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
            if (chatRuntime != null) {
                aiProviderService.recordCallLog(
                        currentUser.userId(),
                        chatRuntime.config(),
                        "EXAM_GRADE",
                        0, 0, 0,
                        latencyMs,
                        "FAILED",
                        ex.getMessage()
                );
            }
            for (Map<String, Object> item : aiItems) {
                String qid = String.valueOf(item.get("question_id"));
                ExamAttemptAnswer ans = answerByQid.get(qid);
                ExamAttemptDtos.SnapshotQuestion sq = snapshotByQid.get(qid);
                if (ans == null || sq == null) continue;
                // 若是填空题已有客观判分结果，保留客观判分即可
                if ("FILL_BLANK".equalsIgnoreCase(sq.questionType())) {
                    continue;
                }
                boolean answered = Integer.valueOf(1).equals(ans.getIsAnswered());
                ans.setAiScore(BigDecimal.ZERO);
                ans.setFinalScore(BigDecimal.ZERO);
                ans.setIsCorrect(0);
                ans.setNeedsManualReview(answered ? 1 : 0);
                ExamGradingDtos.GradingDetailDto fallbackDetail = new ExamGradingDtos.GradingDetailDto(
                        answered ? "JAVA_FALLBACK" : "EMPTY_ANSWER",
                        answered ? 0.0 : 1.0,
                        List.of(),
                        List.of(),
                        List.of(),
                        answered ? "AI 批改服务暂时不可用，已标记为待人工复核，可直接手动调分或稍后重新 AI 批改。" : "未作答，得 0 分。",
                        answered ? "建议检查 AI 服务与模型配置后点击「重新 AI 批改」，或手动评分。" : "建议回顾解析重新作答。",
                        null
                );
                ans.setGradingDetailJson(toJson(fallbackDetail));
                answerMapper.updateById(ans);
            }
        }
    }

    private void applyPythonGradeResult(
            JsonNode r,
            Map<String, ExamAttemptDtos.SnapshotQuestion> snapshotByQid,
            Map<String, ExamAttemptAnswer> answerByQid
    ) {
        String qid = r.path("question_id").asText("");
        ExamAttemptAnswer ans = answerByQid.get(qid);
        ExamAttemptDtos.SnapshotQuestion sq = snapshotByQid.get(qid);
        if (ans == null || sq == null) return;

        double maxScore = sq.score();
        double suggested = Math.max(0.0, Math.min(maxScore, roundHalf(r.path("suggested_score").asDouble(0.0))));

        // 对于填空题 AI 语义复核，只在不低于精确匹配分时采纳更高分（避免误杀精确命中）
        if ("FILL_BLANK".equalsIgnoreCase(sq.questionType())) {
            double autoScore = ans.getAutoScore() != null ? ans.getAutoScore().doubleValue() : 0.0;
            if (suggested <= autoScore) {
                return;
            }
        }

        List<ExamGradingDtos.RubricGradeItemDto> rubricResults = new ArrayList<>();
        JsonNode rrNode = r.path("rubric_results");
        if (rrNode.isArray()) {
            for (JsonNode item : rrNode) {
                rubricResults.add(new ExamGradingDtos.RubricGradeItemDto(
                        item.path("point").asText(""),
                        item.path("max_score").asDouble(0.0),
                        item.path("earned_score").asDouble(0.0),
                        item.path("status").asText("MISS"),
                        item.path("comment").asText("")
                ));
            }
        }

        ExamGradingDtos.GradingDetailDto detail = new ExamGradingDtos.GradingDetailDto(
                r.path("grader_mode").asText("AI_RUBRIC"),
                r.path("confidence").asDouble(0.75),
                rubricResults,
                jsonArrayToStrings(r.path("hit_points")),
                jsonArrayToStrings(r.path("missing_points")),
                r.path("deduction_reason").asText(""),
                r.path("overall_feedback").asText(""),
                r.path("handwriting_transcript").isNull() ? null : r.path("handwriting_transcript").asText(null)
        );

        ans.setAiScore(BigDecimal.valueOf(suggested));
        ans.setFinalScore(BigDecimal.valueOf(suggested));
        ans.setIsCorrect(scoreToCorrectness(suggested, maxScore));
        ans.setNeedsManualReview(r.path("needs_manual_review").asBoolean(false) ? 1 : 0);
        ans.setGradingDetailJson(toJson(detail));
        answerMapper.updateById(ans);
    }

    private Map<String, Object> buildAiGradeItem(
            ExamAttemptDtos.SnapshotQuestion sq,
            ExamAttemptAnswer ans,
            Object userAnswer
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("question_id", sq.questionId());
        map.put("question_type", sq.questionType());
        map.put("stem", sq.stem());
        map.put("max_score", sq.score());
        map.put("standard_answer", sq.standardAnswer());
        map.put("analysis", sq.analysis() != null ? sq.analysis() : "");
        List<Map<String, Object>> rubricList = new ArrayList<>();
        if (sq.scoringRubric() != null) {
            for (ExamDtos.RubricPointDto rp : sq.scoringRubric()) {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("point", rp.point());
                rm.put("score", rp.score());
                rm.put("keywords", rp.keywords() != null ? rp.keywords() : List.of());
                rubricList.add(rm);
            }
        }
        map.put("scoring_rubric", rubricList);
        map.put("user_answer", userAnswer);
        if (ans.getHandwritingImageKey() != null && !ans.getHandwritingImageKey().isBlank()) {
            map.put("handwriting_image_key", ans.getHandwritingImageKey());
            map.put("minio_bucket", minioStorageService.getRawBucket());
        }
        return map;
    }

    // ==================== Totals, Permissions & Report Builder ====================

    private void recomputeAttemptTotals(ExamAttempt attempt, List<ExamAttemptAnswer> answers) {
        double objScore = 0.0;
        double subScore = 0.0;
        int needsReviewCount = 0;

        for (ExamAttemptAnswer a : answers) {
            double sc = a.getFinalScore() != null ? a.getFinalScore().doubleValue() : 0.0;
            String t = a.getQuestionType() != null ? a.getQuestionType().toUpperCase(Locale.ROOT) : "";
            if (OBJECTIVE_TYPES.contains(t)) {
                objScore += sc;
            } else {
                subScore += sc;
            }
            if (Integer.valueOf(1).equals(a.getNeedsManualReview())) {
                needsReviewCount++;
            }
        }

        objScore = roundOneDecimal(objScore);
        subScore = roundOneDecimal(subScore);
        double total = roundOneDecimal(objScore + subScore);

        attempt.setObjectiveScore(BigDecimal.valueOf(objScore));
        attempt.setSubjectiveScore(BigDecimal.valueOf(subScore));
        attempt.setTotalScore(BigDecimal.valueOf(total));
        attempt.setGradingStatus(needsReviewCount > 0 ? "NEEDS_REVIEW" : "COMPLETED");
    }

    private ExamGradingDtos.AttemptGradingReportResponse buildReportResponse(
            AuthenticatedUser currentUser,
            ExamAttempt attempt,
            ExamAttemptDtos.PaperSnapshot snapshot,
            List<ExamAttemptAnswer> answers
    ) {
        Map<String, ExamAttemptAnswer> ansMap = new LinkedHashMap<>();
        for (ExamAttemptAnswer a : answers) {
            ansMap.put(String.valueOf(a.getQuestionId()), a);
        }

        List<ExamGradingDtos.ReportQuestionDto> reportQuestions = new ArrayList<>();
        double objMax = 0.0;
        double subMax = 0.0;
        double objEarned = 0.0;
        double subEarned = 0.0;
        int correctCnt = 0;
        int partialCnt = 0;
        int wrongCnt = 0;
        int needsReviewCnt = 0;

        for (ExamAttemptDtos.SnapshotQuestion sq : snapshot.questions()) {
            ExamAttemptAnswer a = ansMap.get(sq.questionId());
            String t = sq.questionType() != null ? sq.questionType().toUpperCase(Locale.ROOT) : "";
            double qMax = sq.score();
            double qFinal = (a != null && a.getFinalScore() != null) ? a.getFinalScore().doubleValue() : 0.0;
            if (OBJECTIVE_TYPES.contains(t)) {
                objMax += qMax;
                objEarned += qFinal;
            } else {
                subMax += qMax;
                subEarned += qFinal;
            }

            Integer corr = a != null ? a.getIsCorrect() : 0;
            if (Integer.valueOf(1).equals(corr)) correctCnt++;
            else if (Integer.valueOf(2).equals(corr)) partialCnt++;
            else wrongCnt++;

            boolean review = a != null && Integer.valueOf(1).equals(a.getNeedsManualReview());
            if (review) needsReviewCnt++;

            reportQuestions.add(new ExamGradingDtos.ReportQuestionDto(
                    sq.questionId(),
                    sq.orderNo(),
                    sq.questionType(),
                    sq.difficulty(),
                    sq.score(),
                    sq.stem(),
                    sq.options() != null ? sq.options() : List.of(),
                    a != null ? parseJsonAny(a.getUserAnswerJson()) : null,
                    a != null && Integer.valueOf(1).equals(a.getIsAnswered()),
                    a != null && Integer.valueOf(1).equals(a.getIsFlagged()),
                    a != null && a.getHandwritingImageKey() != null && !a.getHandwritingImageKey().isBlank(),
                    a != null ? a.getHandwritingImageName() : null,
                    sq.standardAnswer(),
                    sq.analysis() != null ? sq.analysis() : "",
                    sq.scoringRubric() != null ? sq.scoringRubric() : List.of(),
                    sq.sourceAnchors() != null ? sq.sourceAnchors() : List.of(),
                    a != null && a.getAutoScore() != null ? a.getAutoScore().doubleValue() : null,
                    a != null && a.getAiScore() != null ? a.getAiScore().doubleValue() : null,
                    a != null && a.getFinalScore() != null ? a.getFinalScore().doubleValue() : 0.0,
                    corr,
                    review,
                    a != null ? parseGradingDetail(a.getGradingDetailJson()) : null,
                    a != null ? parseAdjustLogs(a.getManualAdjustLogJson()) : List.of()
            ));
        }

        double maxScore = roundOneDecimal(objMax + subMax);
        double totalEarned = roundOneDecimal(objEarned + subEarned);
        double accuracy = maxScore > 0 ? roundOneDecimal((totalEarned / maxScore) * 100.0) : 0.0;

        return new ExamGradingDtos.AttemptGradingReportResponse(
                String.valueOf(attempt.getId()),
                String.valueOf(attempt.getPaperId()),
                String.valueOf(attempt.getKbId()),
                attempt.getPaperTitle(),
                attempt.getExamScope() != null ? attempt.getExamScope() : "PERSONAL",
                attempt.getAnswerReleasePolicy() != null ? attempt.getAnswerReleasePolicy() : "IMMEDIATE_AFTER_SUBMIT",
                attempt.getMultiChoicePolicy() != null ? attempt.getMultiChoicePolicy() : "HALF_ON_PARTIAL",
                attempt.getStatus(),
                attempt.getGradingStatus() != null ? attempt.getGradingStatus() : "COMPLETED",
                attempt.getStartedAt(),
                attempt.getSubmittedAt(),
                Integer.valueOf(1).equals(attempt.getAutoSubmitted()),
                attempt.getDurationMinutes() != null ? attempt.getDurationMinutes() : 60,
                reportQuestions.size(),
                attempt.getAnsweredCount() != null ? attempt.getAnsweredCount() : 0,
                correctCnt,
                partialCnt,
                wrongCnt,
                needsReviewCnt,
                maxScore,
                roundOneDecimal(objMax),
                roundOneDecimal(subMax),
                roundOneDecimal(objEarned),
                roundOneDecimal(subEarned),
                totalEarned,
                accuracy,
                canManualAdjust(currentUser, attempt),
                reportQuestions
        );
    }

    private ExamAttempt requireViewPermission(AuthenticatedUser currentUser, Long attemptId) {
        ExamAttempt attempt = attemptMapper.selectById(attemptId);
        if (attempt == null) {
            throw BusinessException.notFound(40441, "答题记录不存在");
        }
        if (Objects.equals(attempt.getUserId(), currentUser.userId())) {
            return attempt;
        }
        // M3 工作组统考允许出卷人、工作组组长/管理员或系统管理员查看批改报告
        if ("GROUP".equalsIgnoreCase(attempt.getExamScope())) {
            ExamPaper paper = paperMapper.selectById(attempt.getPaperId());
            if ((paper != null && Objects.equals(paper.getUserId(), currentUser.userId()))
                    || (paper != null && paper.getTargetGroupId() != null && kbPermissionService != null
                    && kbPermissionService.isGroupAdminOrOwner(currentUser.userId(), paper.getTargetGroupId()))
                    || "ADMIN".equalsIgnoreCase(currentUser.role())) {
                return attempt;
            }
        }
        throw BusinessException.forbidden(40341, "无权访问他人的答题批改报告");
    }

    /**
     * 调分权限隔离（REQ-004 2.9）：
     * - 个人自测（PERSONAL）：作答者本人可调分
     * - 工作组统考（GROUP）：仅出卷人、工作组 OWNER/ADMIN 或系统管理员可调分，禁止普通作答者自行改分
     */
    boolean canManualAdjust(AuthenticatedUser currentUser, ExamAttempt attempt) {
        if ("GROUP".equalsIgnoreCase(attempt.getExamScope())) {
            if ("ADMIN".equalsIgnoreCase(currentUser.role())) {
                return true;
            }
            ExamPaper paper = paperMapper.selectById(attempt.getPaperId());
            if (paper == null) {
                return false;
            }
            if (Objects.equals(paper.getUserId(), currentUser.userId())) {
                return true;
            }
            return paper.getTargetGroupId() != null
                    && kbPermissionService != null
                    && kbPermissionService.isGroupAdminOrOwner(currentUser.userId(), paper.getTargetGroupId());
        }
        return Objects.equals(attempt.getUserId(), currentUser.userId());
    }

    /**
     * P0-1: 校验当前用户是否有权查看该答卷的标准答案、解析与评分标准。
     * 工作组统考管理员/出卷人随时可看；普通考生受 AFTER_DEADLINE 与 MANUAL 答案公开策略严格约束。
     */
    private void requireAnswersReleased(AuthenticatedUser currentUser, ExamAttempt attempt) {
        if (!"GROUP".equalsIgnoreCase(attempt.getExamScope()) || canManualAdjust(currentUser, attempt)) {
            return;
        }
        String policy = attempt.getAnswerReleasePolicy();
        if ("MANUAL".equalsIgnoreCase(policy)) {
            throw BusinessException.forbidden(40344, "该工作组统考设置为管理员手动公开答案，当前暂不可查看标准答案与解析");
        }
        if ("AFTER_DEADLINE".equalsIgnoreCase(policy)) {
            ExamPaper paper = paperMapper.selectById(attempt.getPaperId());
            if (paper != null && paper.getDeadlineAt() != null && LocalDateTime.now().isBefore(paper.getDeadlineAt())) {
                throw BusinessException.forbidden(40344, "该工作组统考设置为截止后统一公开答案与解析");
            }
        }
    }

    /**
     * 判断该答卷的答案是否已对普通考生公开（用于控制错题本快照同步时机，防止未公开前借错题本泄题）。
     */
    private boolean areAnswersReleasedForExaminee(ExamAttempt attempt) {
        if (!"GROUP".equalsIgnoreCase(attempt.getExamScope())) {
            return true;
        }
        String policy = attempt.getAnswerReleasePolicy();
        if ("MANUAL".equalsIgnoreCase(policy)) {
            return false;
        }
        if ("AFTER_DEADLINE".equalsIgnoreCase(policy)) {
            ExamPaper paper = paperMapper.selectById(attempt.getPaperId());
            return paper == null || paper.getDeadlineAt() == null || !LocalDateTime.now().isBefore(paper.getDeadlineAt());
        }
        return true;
    }

    // ==================== Normalization & Utility Helpers ====================

    private AiProviderService.ResolvedProviderRuntime tryResolveChatProvider(
            AuthenticatedUser currentUser,
            Long preferredProviderId
    ) {
        try {
            if (preferredProviderId != null) {
                return aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", preferredProviderId, "EXAM_GRADE");
            }
            return aiProviderService.resolveRuntimeProvider(currentUser, "CHAT", null, "EXAM_GRADE");
        } catch (BusinessException ex) {
            if (ex.getCode() == 40410) {
                try {
                    return aiProviderService.resolveRuntimeProvider(currentUser, "REASONING", null, "EXAM_GRADE");
                } catch (BusinessException ignored) {
                    return null;
                }
            }
            if (ex.getCode() == 42901) {
                throw ex;
            }
            return null;
        }
    }

    private AiProviderService.ResolvedProviderRuntime tryResolveVisionProvider(AuthenticatedUser currentUser) {
        try {
            return aiProviderService.resolveRuntimeProvider(currentUser, "VISION", null, "EXAM_GRADE_VISION");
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

    private Map<String, Object> buildSimpleProviderMap(AiProviderService.ResolvedProviderRuntime rt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("litellm_model", rt.litellmModel());
        map.put("api_base", rt.config().getBaseUrl());
        map.put("api_key", rt.decryptedApiKey());
        return map;
    }

    private static ObjectiveGradeResult objectiveResult(
            double score,
            int isCorrect,
            String mode,
            String deduction,
            String feedback
    ) {
        return new ObjectiveGradeResult(
                score,
                isCorrect,
                new ExamGradingDtos.GradingDetailDto(
                        mode,
                        1.0,
                        List.of(),
                        isCorrect == 1 ? List.of("选项完全正确") : List.of(),
                        isCorrect == 1 ? List.of() : List.of("未完全命中标准答案"),
                        deduction,
                        feedback,
                        null
                )
        );
    }

    private static String normalizeOptionKey(Object raw) {
        if (raw == null) return "";
        String s = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        if (s.length() > 1 && Character.isLetter(s.charAt(0)) && (s.charAt(1) == '.' || s.charAt(1) == '、')) {
            return s.substring(0, 1);
        }
        return s;
    }

    private static Set<String> normalizeOptionSet(Object raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw == null) return set;
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                String k = normalizeOptionKey(item);
                if (!k.isEmpty()) set.add(k);
            }
        } else {
            String text = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
            for (String part : text.split("[,，、;；\\s]+")) {
                String k = normalizeOptionKey(part);
                if (!k.isEmpty()) set.add(k);
            }
        }
        return set;
    }

    private static String normalizeBooleanToken(Object raw) {
        if (raw == null) return "";
        if (raw instanceof Boolean b) return b ? "TRUE" : "FALSE";
        String s = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        if (TRUE_TOKENS.contains(s)) return "TRUE";
        if (FALSE_TOKENS.contains(s)) return "FALSE";
        return s;
    }

    private static List<String> extractBlankList(Object raw) {
        List<String> list = new ArrayList<>();
        if (raw == null) return list;
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                list.add(item == null ? "" : String.valueOf(item));
            }
        } else {
            String s = String.valueOf(raw);
            if (!s.isBlank()) list.add(s);
        }
        return list;
    }

    /**
     * 填空题标准化（REQ-004 2.9）：忽略首尾空格、英文大小写与全半角字母/数字/常见标点差异。
     */
    static String normalizeFillBlankText(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u3000') {
                sb.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else if (c == '。') {
                sb.append('.');
            } else if (c == '、') {
                sb.append(',');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private int scoreToCorrectness(double score, double maxScore) {
        if (maxScore > 0 && score >= maxScore - 1e-6) return 1;
        return score > 0 ? 2 : 0;
    }

    private static double roundHalf(double val) {
        return Math.round(val * 2.0) / 2.0;
    }

    private double roundOneDecimal(double val) {
        return Math.round(val * 10.0) / 10.0;
    }

    private Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private List<ExamAttemptAnswer> listAnswersByAttempt(Long attemptId) {
        return answerMapper.selectList(
                new LambdaQueryWrapper<ExamAttemptAnswer>()
                        .eq(ExamAttemptAnswer::getAttemptId, attemptId)
                        .orderByAsc(ExamAttemptAnswer::getOrderNo)
        );
    }

    private List<String> jsonArrayToStrings(JsonNode node) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode n : node) {
                String v = n.asText("").trim();
                if (!v.isEmpty()) list.add(v);
            }
        }
        return list;
    }

    private ExamAttemptDtos.PaperSnapshot parseSnapshot(String json) {
        try {
            return objectMapper.readValue(json, ExamAttemptDtos.PaperSnapshot.class);
        } catch (Exception ex) {
            throw BusinessException.internalError("解析历史试卷快照失败");
        }
    }

    private ExamGradingDtos.GradingDetailDto parseGradingDetail(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, ExamGradingDtos.GradingDetailDto.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private List<ExamGradingDtos.ManualAdjustLogDto> parseAdjustLogs(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Object parseJsonAny(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception ex) {
            return json;
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw BusinessException.internalError("序列化批改结果失败");
        }
    }

    public record ObjectiveGradeResult(double score, int isCorrect, ExamGradingDtos.GradingDetailDto detail) {}
}
