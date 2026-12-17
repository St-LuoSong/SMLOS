package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamAttemptDtos;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamAttemptAnswer;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.entity.ExamPaperQuestion;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.ExamPaperQuestionMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在线答题工作台核心服务（TASK-011 / REQ-004 2.8）。
 * 严守考前防答案泄露红线：所有答题中接口仅返回 TakingQuestionDto（不含 standardAnswer/analysis/scoringRubric）。
 */
@Service
public class ExamAttemptService {

    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_SUBMITTED = "SUBMITTED";
    public static final String STATUS_GRADING = "GRADING";
    public static final String STATUS_GRADED = "GRADED";

    public static final String GRADING_NOT_STARTED = "NOT_STARTED";
    public static final String GRADING_PENDING = "PENDING";

    private static final long MAX_HANDWRITING_BYTES = 10L * 1024L * 1024L;
    private static final Set<String> ALLOWED_IMAGE_EXTS = Set.of("png", "jpg", "jpeg", "webp");
    private static final Set<String> SUBJECTIVE_TYPES = Set.of(
            "SHORT_ANSWER", "CALCULATION", "COMPREHENSIVE", "PROGRAMMING"
    );
    private static final Pattern BLANK_PATTERN = Pattern.compile("(_{2,}|（\\s*）|\\(\\s*\\))");

    private final ExamPaperMapper paperMapper;
    private final ExamPaperQuestionMapper questionMapper;
    private final ExamAttemptMapper attemptMapper;
    private final ExamAttemptAnswerMapper answerMapper;
    private final MinioStorageService minioStorageService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    @Autowired
    public ExamAttemptService(
            ExamPaperMapper paperMapper,
            ExamPaperQuestionMapper questionMapper,
            ExamAttemptMapper attemptMapper,
            ExamAttemptAnswerMapper answerMapper,
            MinioStorageService minioStorageService,
            ObjectMapper objectMapper
    ) {
        this(paperMapper, questionMapper, attemptMapper, answerMapper, minioStorageService, objectMapper, Clock.systemDefaultZone());
    }

    ExamAttemptService(
            ExamPaperMapper paperMapper,
            ExamPaperQuestionMapper questionMapper,
            ExamAttemptMapper attemptMapper,
            ExamAttemptAnswerMapper answerMapper,
            MinioStorageService minioStorageService,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.paperMapper = paperMapper;
        this.questionMapper = questionMapper;
        this.attemptMapper = attemptMapper;
        this.answerMapper = answerMapper;
        this.minioStorageService = minioStorageService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 开始在线答题或恢复未过期的进行中会话（刷新/断线恢复）。
     */
    @Transactional
    public ExamAttemptDtos.TakingAttemptResponse startOrResumeAttempt(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = requirePaperOwnership(currentUser, paperId);
        if (!"PUBLISHED".equalsIgnoreCase(paper.getStatus())) {
            throw BusinessException.badRequest(40040, "请先在考前预览页审核并发布试卷后再开始作答");
        }

        LocalDateTime now = now();
        if (paper.getOpenAt() != null && now.isBefore(paper.getOpenAt())) {
            throw BusinessException.badRequest(40041, "当前尚未到达该试卷的开放作答时间");
        }

        // 检查是否已有进行中的作答记录（支持断点恢复）
        List<ExamAttempt> activeList = attemptMapper.selectList(
                new LambdaQueryWrapper<ExamAttempt>()
                        .eq(ExamAttempt::getUserId, currentUser.userId())
                        .eq(ExamAttempt::getPaperId, paperId)
                        .eq(ExamAttempt::getStatus, STATUS_IN_PROGRESS)
                        .orderByDesc(ExamAttempt::getStartedAt)
        );
        for (ExamAttempt existing : activeList) {
            if (existing.getExpiresAt() != null && now.isBefore(existing.getExpiresAt())) {
                return buildTakingResponse(existing, true, now);
            }
            // 已过期则自动交卷，不阻断后续新开作答（若未过试卷总截止时间）
            autoSubmitExpired(existing, now);
        }

        if (paper.getDeadlineAt() != null && !now.isBefore(paper.getDeadlineAt())) {
            throw BusinessException.badRequest(40042, "当前已超过该试卷的最晚截止时间");
        }

        List<ExamPaperQuestion> paperQuestions = questionMapper.selectList(
                new LambdaQueryWrapper<ExamPaperQuestion>()
                        .eq(ExamPaperQuestion::getPaperId, paperId)
                        .orderByAsc(ExamPaperQuestion::getOrderNo)
                        .orderByAsc(ExamPaperQuestion::getId)
        );
        if (paperQuestions.isEmpty()) {
            throw BusinessException.badRequest(40043, "试卷暂无可用题目，无法开始作答");
        }

        int durationMinutes = paper.getDurationMinutes() != null && paper.getDurationMinutes() > 0
                ? paper.getDurationMinutes()
                : 60;
        LocalDateTime expiresAt = now.plusMinutes(durationMinutes);
        if (paper.getDeadlineAt() != null && paper.getDeadlineAt().isBefore(expiresAt)) {
            expiresAt = paper.getDeadlineAt();
        }
        if (!expiresAt.isAfter(now)) {
            throw BusinessException.badRequest(40042, "距离试卷截止时间不足，无法开考");
        }

        // 构建不可变完整试卷快照（含答案/解析/得分点/锚点，仅存于 DB 供交卷后批改与历史复盘使用）
        List<ExamAttemptDtos.SnapshotQuestion> snapshotQuestions = new ArrayList<>();
        BigDecimal totalMaxScore = BigDecimal.ZERO;
        int order = 1;
        for (ExamPaperQuestion q : paperQuestions) {
            BigDecimal qScore = q.getScore() != null ? q.getScore() : BigDecimal.valueOf(5.0);
            totalMaxScore = totalMaxScore.add(qScore);
            Object stdAns = parseJsonAny(q.getStandardAnswerJson());
            int blankCount = "FILL_BLANK".equalsIgnoreCase(q.getQuestionType())
                    ? resolveBlankCount(q.getStem(), stdAns)
                    : 0;
            snapshotQuestions.add(new ExamAttemptDtos.SnapshotQuestion(
                    String.valueOf(q.getId()),
                    q.getBankQuestionId() != null ? String.valueOf(q.getBankQuestionId()) : null,
                    order++,
                    q.getSectionNo() != null ? q.getSectionNo() : 1,
                    q.getQuestionType(),
                    q.getDifficulty() != null ? q.getDifficulty() : "MEDIUM",
                    qScore.doubleValue(),
                    q.getStem(),
                    parseOptions(q.getOptionsJson()),
                    blankCount,
                    stdAns,
                    q.getAnalysis() != null ? q.getAnalysis() : "",
                    parseRubric(q.getScoringRubricJson()),
                    parseStringList(q.getKnowledgeNodeIdsJson()),
                    parseAnchors(q.getSourceAnchorsJson())
            ));
        }

        List<ExamDtos.PaperSectionDto> snapshotSections = parsePaperSections(paper.getLayoutJson());
        ExamAttemptDtos.PaperSnapshot snapshot = new ExamAttemptDtos.PaperSnapshot(
                String.valueOf(paper.getId()),
                String.valueOf(paper.getKbId()),
                paper.getTitle(),
                paper.getDescription(),
                paper.getGenerationMode(),
                paper.getMultiChoicePolicy() != null ? paper.getMultiChoicePolicy() : "HALF_ON_PARTIAL",
                durationMinutes,
                totalMaxScore.doubleValue(),
                snapshotQuestions.size(),
                paper.getExamScope() != null ? paper.getExamScope() : "PERSONAL",
                paper.getAnswerReleasePolicy() != null ? paper.getAnswerReleasePolicy() : "IMMEDIATE_AFTER_SUBMIT",
                now,
                snapshotSections,
                snapshotQuestions
        );

        ExamAttempt attempt = new ExamAttempt();
        attempt.setPaperId(paper.getId());
        attempt.setUserId(currentUser.userId());
        attempt.setKbId(paper.getKbId());
        attempt.setPaperTitle(paper.getTitle());
        attempt.setExamScope(snapshot.examScope());
        attempt.setAnswerReleasePolicy(snapshot.answerReleasePolicy());
        attempt.setMultiChoicePolicy(snapshot.multiChoicePolicy());
        attempt.setStatus(STATUS_IN_PROGRESS);
        attempt.setStartedAt(now);
        attempt.setExpiresAt(expiresAt);
        attempt.setAutoSubmitted(0);
        attempt.setDurationMinutes(durationMinutes);
        attempt.setQuestionCount(snapshotQuestions.size());
        attempt.setAnsweredCount(0);
        attempt.setMaxScore(totalMaxScore);
        attempt.setGradingStatus(GRADING_NOT_STARTED);
        attempt.setPaperSnapshotJson(toJson(snapshot));
        attempt.setDeleted(0);
        attemptMapper.insert(attempt);

        for (ExamAttemptDtos.SnapshotQuestion sq : snapshotQuestions) {
            ExamAttemptAnswer ans = new ExamAttemptAnswer();
            ans.setAttemptId(attempt.getId());
            ans.setQuestionId(Long.parseLong(sq.questionId()));
            ans.setOrderNo(sq.orderNo());
            ans.setQuestionType(sq.questionType());
            ans.setMaxScore(BigDecimal.valueOf(sq.score()));
            ans.setIsAnswered(0);
            ans.setIsFlagged(0);
            ans.setNeedsManualReview(0);
            ans.setSavedAt(now);
            answerMapper.insert(ans);
        }

        return buildTakingResponse(attempt, false, now);
    }

    /**
     * 获取在线答题工作台状态（刷新恢复 + 服务端倒计时校准 + 过期自动交卷 + 考前零答案泄露）。
     */
    @Transactional
    public ExamAttemptDtos.TakingAttemptResponse getAttemptTakingView(AuthenticatedUser currentUser, Long attemptId) {
        ExamAttempt attempt = requireAttemptOwnership(currentUser, attemptId);
        LocalDateTime now = now();
        if (STATUS_IN_PROGRESS.equals(attempt.getStatus())
                && attempt.getExpiresAt() != null
                && !now.isBefore(attempt.getExpiresAt())) {
            autoSubmitExpired(attempt, now);
        }
        return buildTakingResponse(attempt, false, now);
    }

    /**
     * 自动保存单题或批量答案与标记状态。
     */
    @Transactional
    public ExamAttemptDtos.SaveAnswersResponse saveAnswers(
            AuthenticatedUser currentUser,
            Long attemptId,
            ExamAttemptDtos.SaveAnswersRequest request
    ) {
        ExamAttempt attempt = requireAttemptOwnership(currentUser, attemptId);
        LocalDateTime now = now();

        if (!STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.conflict(40940, "本次作答已交卷，无法继续修改答案");
        }
        // 允许 2 秒网络延迟宽限；超过则服务端强制超时自动交卷
        if (attempt.getExpiresAt() != null && now.isAfter(attempt.getExpiresAt().plusSeconds(2))) {
            autoSubmitExpired(attempt, now);
            List<ExamAttemptAnswer> latest = listAnswersByAttempt(attempt.getId());
            int flagged = countFlagged(latest);
            return new ExamAttemptDtos.SaveAnswersResponse(
                    String.valueOf(attempt.getId()),
                    attempt.getStatus(),
                    true,
                    attempt.getSubmittedAt(),
                    0L,
                    attempt.getAnsweredCount() != null ? attempt.getAnsweredCount() : 0,
                    flagged
            );
        }

        List<ExamAttemptAnswer> existingAnswers = listAnswersByAttempt(attempt.getId());
        Map<String, ExamAttemptAnswer> answerByQid = new LinkedHashMap<>();
        for (ExamAttemptAnswer a : existingAnswers) {
            answerByQid.put(String.valueOf(a.getQuestionId()), a);
        }

        for (ExamAttemptDtos.AnswerSaveItem item : request.items()) {
            ExamAttemptAnswer record = answerByQid.get(item.questionId().trim());
            if (record == null) {
                throw BusinessException.notFound(40441, "答题记录中不存在题目 ID: " + item.questionId());
            }

            if (item.flagged() != null) {
                record.setIsFlagged(Boolean.TRUE.equals(item.flagged()) ? 1 : 0);
            }

            Object normalized = normalizeUserAnswer(record.getQuestionType(), item.userAnswer());
            record.setUserAnswerJson(normalized != null ? toJson(normalized) : null);
            boolean hasTextAnswer = isAnswerNonEmpty(record.getQuestionType(), normalized);
            boolean hasImage = record.getHandwritingImageKey() != null && !record.getHandwritingImageKey().isBlank();
            record.setIsAnswered((hasTextAnswer || hasImage) ? 1 : 0);
            record.setSavedAt(now);
            answerMapper.updateById(record);
        }

        int answeredCount = countAnswered(existingAnswers);
        int flaggedCount = countFlagged(existingAnswers);
        attempt.setAnsweredCount(answeredCount);
        attemptMapper.updateById(attempt);

        long remainingSeconds = computeRemainingSeconds(attempt, now);
        return new ExamAttemptDtos.SaveAnswersResponse(
                String.valueOf(attempt.getId()),
                attempt.getStatus(),
                false,
                now,
                remainingSeconds,
                answeredCount,
                flaggedCount
        );
    }

    /**
     * 提交试卷（支持手动交卷与倒计时归零自动交卷，幂等）。
     */
    @Transactional
    public ExamAttemptDtos.SubmitAttemptResponse submitAttempt(
            AuthenticatedUser currentUser,
            Long attemptId,
            boolean clientAutoSubmitted
    ) {
        ExamAttempt attempt = requireAttemptOwnership(currentUser, attemptId);
        LocalDateTime now = now();

        if (!STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            return toSubmitResponse(attempt, "试卷已提交，无需重复交卷");
        }

        List<ExamAttemptAnswer> answers = listAnswersByAttempt(attempt.getId());
        int answeredCount = countAnswered(answers);
        boolean timedOut = attempt.getExpiresAt() != null && !now.isBefore(attempt.getExpiresAt());
        boolean isAuto = clientAutoSubmitted || timedOut;

        attempt.setStatus(STATUS_SUBMITTED);
        attempt.setSubmittedAt(timedOut ? attempt.getExpiresAt() : now);
        attempt.setAutoSubmitted(isAuto ? 1 : 0);
        attempt.setAnsweredCount(answeredCount);
        attempt.setGradingStatus(GRADING_PENDING);
        attemptMapper.updateById(attempt);

        return toSubmitResponse(
                attempt,
                isAuto ? "考试时间已到，系统已为您自动交卷并锁定答卷快照" : "交卷成功！已保存您的完整作答记录"
        );
    }

    /**
     * 上传主观/计算题可选手写演算图片（REQ-004 2.8，留存 MinIO，供后续 Vision 批改）。
     */
    @Transactional
    public ExamAttemptDtos.HandwritingUploadResponse uploadHandwritingImage(
            AuthenticatedUser currentUser,
            Long attemptId,
            Long questionId,
            MultipartFile file
    ) {
        ExamAttempt attempt = requireAttemptOwnership(currentUser, attemptId);
        LocalDateTime now = now();
        ensureEditableAttempt(attempt, now);

        ExamAttemptAnswer answer = requireAttemptAnswer(attemptId, questionId);
        if (!SUBJECTIVE_TYPES.contains(answer.getQuestionType())) {
            throw BusinessException.badRequest(40044, "仅简答、计算与综合分析题支持上传手写演算图片");
        }
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest(40045, "请先选择要上传的手写演算图片");
        }
        if (file.getSize() > MAX_HANDWRITING_BYTES) {
            throw BusinessException.badRequest(40046, "单张手写演算图片不能超过 10MB");
        }

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename().trim() : "handwriting.png";
        String ext = extractExtension(originalName);
        if (!ALLOWED_IMAGE_EXTS.contains(ext)) {
            throw BusinessException.badRequest(40047, "仅支持 PNG / JPG / JPEG / WEBP 格式图片");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw BusinessException.badRequest(40048, "读取上传图片内容失败");
        }

        String bucket = minioStorageService.getRawBucket();
        String oldKey = answer.getHandwritingImageKey();
        String newKey = "handwriting/" + currentUser.userId() + "/" + attemptId + "/" + questionId
                + "_" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        String contentType = switch (ext) {
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            default -> "image/jpeg";
        };
        minioStorageService.uploadBytes(bucket, newKey, bytes, contentType);
        if (oldKey != null && !oldKey.isBlank()) {
            minioStorageService.removeObjectQuietly(bucket, oldKey);
        }

        answer.setHandwritingImageKey(newKey);
        answer.setHandwritingImageName(originalName.length() > 200 ? originalName.substring(0, 200) : originalName);
        answer.setIsAnswered(1);
        answer.setSavedAt(now);
        answerMapper.updateById(answer);

        int answeredCount = countAnswered(listAnswersByAttempt(attemptId));
        attempt.setAnsweredCount(answeredCount);
        attemptMapper.updateById(attempt);

        return new ExamAttemptDtos.HandwritingUploadResponse(
                String.valueOf(attemptId),
                String.valueOf(questionId),
                true,
                answer.getHandwritingImageName(),
                now
        );
    }

    /**
     * 授权流式读取手写演算图片（支持考生本人、统考出卷人、工作组 OWNER/ADMIN 与系统管理员复核查看）。
     */
    public HandwritingDownload openHandwritingImage(AuthenticatedUser currentUser, Long attemptId, Long questionId) {
        ExamAttempt attempt = attemptMapper.selectById(attemptId);
        if (attempt == null) {
            throw BusinessException.notFound(40441, "答题记录不存在");
        }
        boolean allowed = Objects.equals(attempt.getUserId(), currentUser.userId());
        if (!allowed && "GROUP".equalsIgnoreCase(attempt.getExamScope())) {
            ExamPaper paper = paperMapper.selectById(attempt.getPaperId());
            allowed = "ADMIN".equalsIgnoreCase(currentUser.role())
                    || (paper != null && Objects.equals(paper.getUserId(), currentUser.userId()))
                    || (paper != null && paper.getTargetGroupId() != null && kbPermissionService != null
                    && kbPermissionService.isGroupAdminOrOwner(currentUser.userId(), paper.getTargetGroupId()));
        }
        if (!allowed) {
            throw BusinessException.forbidden(40341, "无权访问他人的手写演算图片");
        }
        ExamAttemptAnswer answer = requireAttemptAnswer(attemptId, questionId);
        if (answer.getHandwritingImageKey() == null || answer.getHandwritingImageKey().isBlank()) {
            throw BusinessException.notFound(40442, "该题尚未上传手写演算图片");
        }
        String ext = extractExtension(answer.getHandwritingImageName());
        String contentType = switch (ext) {
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            default -> "image/jpeg";
        };
        InputStream stream = minioStorageService.downloadStream(
                minioStorageService.getRawBucket(),
                answer.getHandwritingImageKey()
        );
        return new HandwritingDownload(
                answer.getHandwritingImageName() != null ? answer.getHandwritingImageName() : "handwriting.png",
                contentType,
                stream
        );
    }

    /**
     * 删除答题中上传的手写演算图片。
     */
    @Transactional
    public void deleteHandwritingImage(AuthenticatedUser currentUser, Long attemptId, Long questionId) {
        ExamAttempt attempt = requireAttemptOwnership(currentUser, attemptId);
        LocalDateTime now = now();
        ensureEditableAttempt(attempt, now);

        ExamAttemptAnswer answer = requireAttemptAnswer(attemptId, questionId);
        if (answer.getHandwritingImageKey() != null && !answer.getHandwritingImageKey().isBlank()) {
            minioStorageService.removeObjectQuietly(minioStorageService.getRawBucket(), answer.getHandwritingImageKey());
        }
        answer.setHandwritingImageKey(null);
        answer.setHandwritingImageName(null);
        Object existing = parseJsonAny(answer.getUserAnswerJson());
        answer.setIsAnswered(isAnswerNonEmpty(answer.getQuestionType(), existing) ? 1 : 0);
        answer.setSavedAt(now);
        answerMapper.updateById(answer);

        attempt.setAnsweredCount(countAnswered(listAnswersByAttempt(attemptId)));
        attemptMapper.updateById(attempt);
    }

    /**
     * 查询当前用户的答题记录列表（可按 paperId 过滤，同时自动结算已过期会话）。
     */
    @Transactional
    public List<ExamAttemptDtos.AttemptSummaryResponse> listAttempts(AuthenticatedUser currentUser, Long paperId) {
        LambdaQueryWrapper<ExamAttempt> wrapper = new LambdaQueryWrapper<ExamAttempt>()
                .eq(ExamAttempt::getUserId, currentUser.userId())
                .orderByDesc(ExamAttempt::getStartedAt);
        if (paperId != null) {
            wrapper.eq(ExamAttempt::getPaperId, paperId);
        }
        List<ExamAttempt> list = attemptMapper.selectList(wrapper);
        LocalDateTime now = now();
        List<ExamAttemptDtos.AttemptSummaryResponse> result = new ArrayList<>();
        for (ExamAttempt a : list) {
            if (STATUS_IN_PROGRESS.equals(a.getStatus())
                    && a.getExpiresAt() != null
                    && !now.isBefore(a.getExpiresAt())) {
                autoSubmitExpired(a, now);
            }
            result.add(new ExamAttemptDtos.AttemptSummaryResponse(
                    String.valueOf(a.getId()),
                    String.valueOf(a.getPaperId()),
                    String.valueOf(a.getKbId()),
                    a.getPaperTitle(),
                    a.getStatus(),
                    a.getDurationMinutes() != null ? a.getDurationMinutes() : 60,
                    a.getStartedAt(),
                    a.getExpiresAt(),
                    computeRemainingSeconds(a, now),
                    a.getSubmittedAt(),
                    Integer.valueOf(1).equals(a.getAutoSubmitted()),
                    a.getQuestionCount() != null ? a.getQuestionCount() : 0,
                    a.getAnsweredCount() != null ? a.getAnsweredCount() : 0,
                    a.getMaxScore() != null ? a.getMaxScore().doubleValue() : 0.0,
                    a.getTotalScore() != null ? a.getTotalScore().doubleValue() : null,
                    a.getGradingStatus() != null ? a.getGradingStatus() : GRADING_NOT_STARTED
            ));
        }
        return result;
    }

    // ==================== Internal Helpers ====================

    private void autoSubmitExpired(ExamAttempt attempt, LocalDateTime now) {
        if (!STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            return;
        }
        List<ExamAttemptAnswer> answers = listAnswersByAttempt(attempt.getId());
        attempt.setStatus(STATUS_SUBMITTED);
        attempt.setSubmittedAt(attempt.getExpiresAt() != null ? attempt.getExpiresAt() : now);
        attempt.setAutoSubmitted(1);
        attempt.setAnsweredCount(countAnswered(answers));
        attempt.setGradingStatus(GRADING_PENDING);
        attemptMapper.updateById(attempt);
    }

    private void ensureEditableAttempt(ExamAttempt attempt, LocalDateTime now) {
        if (!STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.conflict(40940, "本次作答已交卷，无法继续修改");
        }
        if (attempt.getExpiresAt() != null && now.isAfter(attempt.getExpiresAt().plusSeconds(2))) {
            autoSubmitExpired(attempt, now);
            throw BusinessException.conflict(40941, "考试时间已到，系统已自动交卷");
        }
    }

    private ExamAttemptDtos.TakingAttemptResponse buildTakingResponse(
            ExamAttempt attempt,
            boolean resumed,
            LocalDateTime now
    ) {
        ExamAttemptDtos.PaperSnapshot snapshot = parseSnapshot(attempt.getPaperSnapshotJson());
        List<ExamAttemptAnswer> answers = listAnswersByAttempt(attempt.getId());
        Map<String, ExamAttemptAnswer> answerMap = new LinkedHashMap<>();
        for (ExamAttemptAnswer a : answers) {
            answerMap.put(String.valueOf(a.getQuestionId()), a);
        }

        List<ExamAttemptDtos.TakingQuestionDto> safeQuestions = new ArrayList<>();
        int answeredCount = 0;
        int flaggedCount = 0;
        for (ExamAttemptDtos.SnapshotQuestion sq : snapshot.questions()) {
            ExamAttemptAnswer a = answerMap.get(sq.questionId());
            Object userAnswer = a != null ? parseJsonAny(a.getUserAnswerJson()) : null;
            boolean answered = a != null && Integer.valueOf(1).equals(a.getIsAnswered());
            boolean flagged = a != null && Integer.valueOf(1).equals(a.getIsFlagged());
            boolean hasImg = a != null && a.getHandwritingImageKey() != null && !a.getHandwritingImageKey().isBlank();
            if (answered) answeredCount++;
            if (flagged) flaggedCount++;

            // 严守防答案泄露红线：只映射作答所需安全字段，绝对不透出 standardAnswer / analysis / scoringRubric / sourceAnchors
            safeQuestions.add(new ExamAttemptDtos.TakingQuestionDto(
                    sq.questionId(),
                    sq.orderNo(),
                    sq.sectionNo() != null ? sq.sectionNo() : 1,
                    sq.questionType(),
                    sq.difficulty(),
                    sq.score(),
                    sq.stem(),
                    sq.options() != null ? sq.options() : List.of(),
                    sq.blankCount(),
                    userAnswer,
                    answered,
                    flagged,
                    hasImg,
                    a != null ? a.getHandwritingImageName() : null
            ));
        }

        return new ExamAttemptDtos.TakingAttemptResponse(
                String.valueOf(attempt.getId()),
                String.valueOf(attempt.getPaperId()),
                String.valueOf(attempt.getKbId()),
                attempt.getPaperTitle(),
                attempt.getStatus(),
                attempt.getMultiChoicePolicy() != null ? attempt.getMultiChoicePolicy() : "HALF_ON_PARTIAL",
                attempt.getDurationMinutes() != null ? attempt.getDurationMinutes() : 60,
                attempt.getStartedAt(),
                attempt.getExpiresAt(),
                now,
                computeRemainingSeconds(attempt, now),
                attempt.getSubmittedAt(),
                Integer.valueOf(1).equals(attempt.getAutoSubmitted()),
                safeQuestions.size(),
                answeredCount,
                flaggedCount,
                attempt.getMaxScore() != null ? attempt.getMaxScore().doubleValue() : snapshot.totalScore(),
                attempt.getGradingStatus() != null ? attempt.getGradingStatus() : GRADING_NOT_STARTED,
                resumed,
                snapshot.sections() != null ? snapshot.sections() : List.of(),
                safeQuestions
        );
    }

    private List<ExamDtos.PaperSectionDto> parsePaperSections(String layoutJson) {
        if (layoutJson == null || layoutJson.isBlank()) return List.of();
        try {
            return objectMapper.readValue(layoutJson, new TypeReference<>() {});
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private ExamAttemptDtos.SubmitAttemptResponse toSubmitResponse(ExamAttempt attempt, String message) {
        return new ExamAttemptDtos.SubmitAttemptResponse(
                String.valueOf(attempt.getId()),
                String.valueOf(attempt.getPaperId()),
                attempt.getPaperTitle(),
                attempt.getStatus(),
                attempt.getSubmittedAt(),
                Integer.valueOf(1).equals(attempt.getAutoSubmitted()),
                attempt.getQuestionCount() != null ? attempt.getQuestionCount() : 0,
                attempt.getAnsweredCount() != null ? attempt.getAnsweredCount() : 0,
                attempt.getMaxScore() != null ? attempt.getMaxScore().doubleValue() : 0.0,
                attempt.getGradingStatus() != null ? attempt.getGradingStatus() : GRADING_PENDING,
                message
        );
    }

    private ExamPaper requirePaperOwnership(AuthenticatedUser currentUser, Long paperId) {
        ExamPaper paper = paperMapper.selectById(paperId);
        if (paper == null) {
            throw BusinessException.notFound(40440, "试卷不存在或已删除");
        }
        if (Objects.equals(paper.getUserId(), currentUser.userId())) {
            return paper;
        }
        if ("GROUP".equalsIgnoreCase(paper.getExamScope())
                && paper.getTargetGroupId() != null
                && kbPermissionService != null
                && kbPermissionService.isGroupMember(currentUser.userId(), paper.getTargetGroupId())) {
            return paper;
        }
        throw BusinessException.forbidden(40340, "无权访问他人试卷");
    }

    private ExamAttempt requireAttemptOwnership(AuthenticatedUser currentUser, Long attemptId) {
        ExamAttempt attempt = attemptMapper.selectById(attemptId);
        if (attempt == null) {
            throw BusinessException.notFound(40441, "答题记录不存在");
        }
        if (!Objects.equals(attempt.getUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40341, "无权访问他人的答题记录");
        }
        return attempt;
    }

    private ExamAttemptAnswer requireAttemptAnswer(Long attemptId, Long questionId) {
        ExamAttemptAnswer answer = answerMapper.selectOne(
                new LambdaQueryWrapper<ExamAttemptAnswer>()
                        .eq(ExamAttemptAnswer::getAttemptId, attemptId)
                        .eq(ExamAttemptAnswer::getQuestionId, questionId)
        );
        if (answer == null) {
            throw BusinessException.notFound(40441, "答题记录中不存在该题目");
        }
        return answer;
    }

    private List<ExamAttemptAnswer> listAnswersByAttempt(Long attemptId) {
        return answerMapper.selectList(
                new LambdaQueryWrapper<ExamAttemptAnswer>()
                        .eq(ExamAttemptAnswer::getAttemptId, attemptId)
                        .orderByAsc(ExamAttemptAnswer::getOrderNo)
        );
    }

    private long computeRemainingSeconds(ExamAttempt attempt, LocalDateTime now) {
        if (!STATUS_IN_PROGRESS.equals(attempt.getStatus()) || attempt.getExpiresAt() == null) {
            return 0L;
        }
        long seconds = Duration.between(now, attempt.getExpiresAt()).getSeconds();
        return Math.max(0L, seconds);
    }

    private int countAnswered(List<ExamAttemptAnswer> answers) {
        int c = 0;
        for (ExamAttemptAnswer a : answers) {
            if (Integer.valueOf(1).equals(a.getIsAnswered())) c++;
        }
        return c;
    }

    private int countFlagged(List<ExamAttemptAnswer> answers) {
        int c = 0;
        for (ExamAttemptAnswer a : answers) {
            if (Integer.valueOf(1).equals(a.getIsFlagged())) c++;
        }
        return c;
    }

    private Object normalizeUserAnswer(String questionType, Object raw) {
        if (raw == null) {
            return null;
        }
        String type = questionType != null ? questionType.toUpperCase(Locale.ROOT) : "";
        if ("MULTI_CHOICE".equals(type)) {
            Set<String> set = new LinkedHashSet<>();
            if (raw instanceof Collection<?> col) {
                for (Object o : col) {
                    if (o != null && !String.valueOf(o).isBlank()) {
                        set.add(String.valueOf(o).trim().toUpperCase(Locale.ROOT));
                    }
                }
            } else if (!String.valueOf(raw).isBlank()) {
                set.add(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
            }
            List<String> sorted = new ArrayList<>(set);
            Collections.sort(sorted);
            return sorted;
        }
        if ("FILL_BLANK".equals(type)) {
            List<String> blanks = new ArrayList<>();
            if (raw instanceof Collection<?> col) {
                for (Object o : col) {
                    blanks.add(o == null ? "" : String.valueOf(o).trim());
                }
            } else {
                blanks.add(String.valueOf(raw).trim());
            }
            return blanks;
        }
        if ("SINGLE_CHOICE".equals(type) || "TRUE_FALSE".equals(type)) {
            String s = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
            return s.isEmpty() ? null : s;
        }
        String text = String.valueOf(raw);
        return text.trim().isEmpty() ? null : text;
    }

    private boolean isAnswerNonEmpty(String questionType, Object normalized) {
        if (normalized == null) return false;
        if (normalized instanceof Collection<?> col) {
            for (Object o : col) {
                if (o != null && !String.valueOf(o).trim().isEmpty()) {
                    return true;
                }
            }
            return false;
        }
        return !String.valueOf(normalized).trim().isEmpty();
    }

    private int resolveBlankCount(String stem, Object standardAnswer) {
        int fromAnswer = 0;
        if (standardAnswer instanceof Collection<?> col) {
            fromAnswer = col.size();
        } else if (standardAnswer != null && !String.valueOf(standardAnswer).isBlank()) {
            fromAnswer = 1;
        }
        int fromStem = 0;
        if (stem != null) {
            Matcher matcher = BLANK_PATTERN.matcher(stem);
            while (matcher.find()) {
                fromStem++;
            }
        }
        return Math.max(1, Math.max(fromAnswer, fromStem));
    }

    private String extractExtension(String filename) {
        if (filename == null) return "";
        int idx = filename.lastIndexOf('.');
        if (idx < 0 || idx == filename.length() - 1) return "";
        return filename.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private ExamAttemptDtos.PaperSnapshot parseSnapshot(String json) {
        try {
            return objectMapper.readValue(json, ExamAttemptDtos.PaperSnapshot.class);
        } catch (Exception ex) {
            throw BusinessException.internalError("读取答题试卷快照失败");
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw BusinessException.internalError("序列化答题数据失败");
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

    private List<ExamDtos.QuestionOptionDto> parseOptions(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<ExamDtos.RubricPointDto> parseRubric(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<ExamDtos.QuestionSourceAnchorDto> parseAnchors(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    public record HandwritingDownload(String filename, String contentType, InputStream stream) {}
}
