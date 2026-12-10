package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ExamAttemptDtos;
import com.smlos.core.dto.ExamDtos;
import com.smlos.core.dto.ExamGradingDtos;
import com.smlos.core.dto.MistakeDtos;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamAttemptAnswer;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.entity.ExamPaperQuestion;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.MistakeBookEntry;
import com.smlos.core.mapper.ChatSessionMapper;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.ExamPaperQuestionMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.MistakeBookMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 错题本自动归集、薄弱点统计、错题重练、一键专项练习卷与试题一键 AI 诊断服务（TASK-013 / REQ-004 2.9 / REQ-005）。
 */
@Service
public class MistakeBookService {

    public static final String MASTERY_UNMASTERED = "UNMASTERED";
    public static final String MASTERY_REVIEWING = "REVIEWING";
    public static final String MASTERY_MASTERED = "MASTERED";
    private static final Set<String> VALID_MASTERY = Set.of(MASTERY_UNMASTERED, MASTERY_REVIEWING, MASTERY_MASTERED);

    private final MistakeBookMapper mistakeBookMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbNodeMapper kbNodeMapper;
    private final ExamPaperMapper paperMapper;
    private final ExamPaperQuestionMapper paperQuestionMapper;
    private final ExamAttemptMapper attemptMapper;
    private final ExamAttemptAnswerMapper attemptAnswerMapper;
    private final ExamAttemptService examAttemptService;
    private final ChatSessionMapper chatSessionMapper;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private KbPermissionService kbPermissionService;

    public MistakeBookService(
            MistakeBookMapper mistakeBookMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbNodeMapper kbNodeMapper,
            ExamPaperMapper paperMapper,
            ExamPaperQuestionMapper paperQuestionMapper,
            ExamAttemptMapper attemptMapper,
            ExamAttemptAnswerMapper attemptAnswerMapper,
            ExamAttemptService examAttemptService,
            ChatSessionMapper chatSessionMapper,
            ObjectMapper objectMapper
    ) {
        this.mistakeBookMapper = mistakeBookMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.paperMapper = paperMapper;
        this.paperQuestionMapper = paperQuestionMapper;
        this.attemptMapper = attemptMapper;
        this.attemptAnswerMapper = attemptAnswerMapper;
        this.examAttemptService = examAttemptService;
        this.chatSessionMapper = chatSessionMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 批改或人工调分后自动归集/更新错题本（按 user_id + question_fingerprint 去重并留存不可变试题快照）。
     */
    @Transactional
    public void syncFromGradedAttempt(
            ExamAttempt attempt,
            ExamAttemptDtos.PaperSnapshot snapshot,
            List<ExamAttemptAnswer> answers
    ) {
        if (attempt == null || snapshot == null || answers == null || answers.isEmpty()) {
            return;
        }
        Map<String, ExamAttemptAnswer> ansByQid = new LinkedHashMap<>();
        for (ExamAttemptAnswer a : answers) {
            ansByQid.put(String.valueOf(a.getQuestionId()), a);
        }

        LocalDateTime now = LocalDateTime.now();
        for (ExamAttemptDtos.SnapshotQuestion sq : snapshot.questions()) {
            ExamAttemptAnswer a = ansByQid.get(sq.questionId());
            if (a == null) continue;

            String fp = computeFingerprint(attempt.getKbId(), sq.questionType(), sq.stem());
            MistakeBookEntry existing = mistakeBookMapper.selectOne(
                    new LambdaQueryWrapper<MistakeBookEntry>()
                            .eq(MistakeBookEntry::getUserId, attempt.getUserId())
                            .eq(MistakeBookEntry::getQuestionFingerprint, fp)
                            .last("LIMIT 1")
            );

            boolean isFullCorrect = Integer.valueOf(1).equals(a.getIsCorrect());
            double earned = a.getFinalScore() != null ? a.getFinalScore().doubleValue() : 0.0;

            if (!isFullCorrect) {
                if (existing == null) {
                    MistakeBookEntry entry = new MistakeBookEntry();
                    entry.setUserId(attempt.getUserId());
                    entry.setKbId(attempt.getKbId());
                    entry.setPaperId(attempt.getPaperId());
                    entry.setAttemptId(attempt.getId());
                    entry.setQuestionId(a.getQuestionId());
                    entry.setBankQuestionId(parseOptionalId(sq.bankQuestionId()));
                    entry.setQuestionFingerprint(fp);
                    entry.setQuestionType(sq.questionType());
                    entry.setDifficulty(sq.difficulty() != null ? sq.difficulty() : "MEDIUM");
                    entry.setMasteryStatus(MASTERY_UNMASTERED);
                    entry.setWrongCount(1);
                    entry.setPracticeCount(0);
                    entry.setLastScore(BigDecimal.valueOf(earned));
                    entry.setMaxScore(BigDecimal.valueOf(sq.score()));
                    entry.setLastUserAnswerJson(a.getUserAnswerJson());
                    entry.setLastGradingDetailJson(a.getGradingDetailJson());
                    entry.setQuestionSnapshotJson(toJson(sq));
                    entry.setKnowledgeNodeIdsJson(toJson(sq.knowledgeNodeIds() != null ? sq.knowledgeNodeIds() : List.of()));
                    entry.setLastWrongAt(now);
                    entry.setDeleted(0);
                    mistakeBookMapper.insert(entry);
                } else {
                    boolean newAttempt = !Objects.equals(existing.getAttemptId(), attempt.getId());
                    if (newAttempt) {
                        existing.setWrongCount((existing.getWrongCount() != null ? existing.getWrongCount() : 1) + 1);
                        if (MASTERY_MASTERED.equals(existing.getMasteryStatus())) {
                            existing.setMasteryStatus(MASTERY_REVIEWING);
                        }
                        existing.setLastWrongAt(now);
                    }
                    existing.setPaperId(attempt.getPaperId());
                    existing.setAttemptId(attempt.getId());
                    existing.setQuestionId(a.getQuestionId());
                    existing.setLastScore(BigDecimal.valueOf(earned));
                    existing.setMaxScore(BigDecimal.valueOf(sq.score()));
                    existing.setLastUserAnswerJson(a.getUserAnswerJson());
                    existing.setLastGradingDetailJson(a.getGradingDetailJson());
                    mistakeBookMapper.updateById(existing);
                }
            } else if (existing != null) {
                // 历史错题在新一次作答中获得满分，推进掌握度
                boolean newAttempt = !Objects.equals(existing.getAttemptId(), attempt.getId());
                if (newAttempt) {
                    existing.setPracticeCount((existing.getPracticeCount() != null ? existing.getPracticeCount() : 0) + 1);
                    existing.setLastPracticedAt(now);
                    existing.setLastScore(BigDecimal.valueOf(earned));
                    if (MASTERY_UNMASTERED.equals(existing.getMasteryStatus())) {
                        existing.setMasteryStatus(MASTERY_REVIEWING);
                    } else if (MASTERY_REVIEWING.equals(existing.getMasteryStatus())) {
                        existing.setMasteryStatus(MASTERY_MASTERED);
                    }
                    mistakeBookMapper.updateById(existing);
                }
            }
        }
    }

    /**
     * 多维筛选错题列表（按知识库、知识节点、题型、难度、掌握状态与关键词）。
     */
    public List<MistakeDtos.MistakeEntryResponse> listMistakes(
            AuthenticatedUser currentUser,
            Long kbId,
            String kbNodeId,
            String questionType,
            String difficulty,
            String masteryStatus,
            String keyword
    ) {
        LambdaQueryWrapper<MistakeBookEntry> wrapper = new LambdaQueryWrapper<MistakeBookEntry>()
                .eq(MistakeBookEntry::getUserId, currentUser.userId())
                .orderByDesc(MistakeBookEntry::getLastWrongAt)
                .orderByDesc(MistakeBookEntry::getId);

        if (kbId != null) {
            wrapper.eq(MistakeBookEntry::getKbId, kbId);
        }
        if (questionType != null && !questionType.isBlank() && !"ALL".equalsIgnoreCase(questionType)) {
            wrapper.eq(MistakeBookEntry::getQuestionType, questionType.trim().toUpperCase(Locale.ROOT));
        }
        if (difficulty != null && !difficulty.isBlank() && !"ALL".equalsIgnoreCase(difficulty)) {
            wrapper.eq(MistakeBookEntry::getDifficulty, difficulty.trim().toUpperCase(Locale.ROOT));
        }
        if (masteryStatus != null && !masteryStatus.isBlank() && !"ALL".equalsIgnoreCase(masteryStatus)) {
            wrapper.eq(MistakeBookEntry::getMasteryStatus, masteryStatus.trim().toUpperCase(Locale.ROOT));
        }

        List<MistakeBookEntry> entries = mistakeBookMapper.selectList(wrapper);
        Map<Long, String> kbNames = loadKbNameMap(entries);
        Map<String, String> nodeTitles = loadNodeTitleMap(entries);

        String nodeFilter = kbNodeId != null && !kbNodeId.isBlank() ? kbNodeId.trim() : null;
        String kw = keyword != null && !keyword.isBlank() ? keyword.trim().toLowerCase(Locale.ROOT) : null;

        List<MistakeDtos.MistakeEntryResponse> result = new ArrayList<>();
        for (MistakeBookEntry e : entries) {
            ExamAttemptDtos.SnapshotQuestion sq = parseSnapshotQuestion(e.getQuestionSnapshotJson());
            List<String> nodeIds = parseStringList(e.getKnowledgeNodeIdsJson());
            if (nodeFilter != null && !nodeIds.contains(nodeFilter)) {
                continue;
            }
            if (kw != null) {
                String haystack = ((sq.stem() != null ? sq.stem() : "") + " "
                        + (sq.analysis() != null ? sq.analysis() : "") + " "
                        + (e.getUserNote() != null ? e.getUserNote() : "")).toLowerCase(Locale.ROOT);
                if (!haystack.contains(kw)) {
                    continue;
                }
            }
            result.add(toMistakeResponse(e, sq, nodeIds, kbNames, nodeTitles));
        }
        return result;
    }

    /**
     * 错题本与薄弱点多维统计（按掌握度、题型、知识节点与课程知识库聚合）。
     */
    public MistakeDtos.MistakeStatsResponse getWeakPointStats(AuthenticatedUser currentUser, Long kbId) {
        LambdaQueryWrapper<MistakeBookEntry> wrapper = new LambdaQueryWrapper<MistakeBookEntry>()
                .eq(MistakeBookEntry::getUserId, currentUser.userId());
        if (kbId != null) {
            wrapper.eq(MistakeBookEntry::getKbId, kbId);
        }
        List<MistakeBookEntry> entries = mistakeBookMapper.selectList(wrapper);
        Map<Long, String> kbNames = loadKbNameMap(entries);
        Map<String, String> nodeTitles = loadNodeTitleMap(entries);

        int unmastered = 0;
        int reviewing = 0;
        int mastered = 0;
        Map<String, int[]> typeStats = new LinkedHashMap<>();
        Map<Long, int[]> kbStats = new LinkedHashMap<>();
        Map<String, WeakNodeAcc> nodeAccMap = new LinkedHashMap<>();

        for (MistakeBookEntry e : entries) {
            String status = e.getMasteryStatus() != null ? e.getMasteryStatus() : MASTERY_UNMASTERED;
            boolean isUnmastered = MASTERY_UNMASTERED.equals(status);
            if (isUnmastered) unmastered++;
            else if (MASTERY_REVIEWING.equals(status)) reviewing++;
            else if (MASTERY_MASTERED.equals(status)) mastered++;

            int[] ts = typeStats.computeIfAbsent(e.getQuestionType(), k -> new int[2]);
            ts[0]++;
            if (isUnmastered) ts[1]++;

            int[] ks = kbStats.computeIfAbsent(e.getKbId(), k -> new int[2]);
            ks[0]++;
            if (isUnmastered) ks[1]++;

            double maxS = e.getMaxScore() != null ? e.getMaxScore().doubleValue() : 5.0;
            double lastS = e.getLastScore() != null ? e.getLastScore().doubleValue() : 0.0;
            double scoreRate = maxS > 0 ? Math.max(0.0, Math.min(1.0, lastS / maxS)) : 0.0;
            int wrongTimes = e.getWrongCount() != null ? e.getWrongCount() : 1;

            List<String> nodeIds = parseStringList(e.getKnowledgeNodeIdsJson());
            for (String nid : nodeIds) {
                WeakNodeAcc acc = nodeAccMap.computeIfAbsent(nid, k -> new WeakNodeAcc(
                        nid,
                        nodeTitles.getOrDefault(nid, "知识节点 #" + nid),
                        String.valueOf(e.getKbId()),
                        kbNames.getOrDefault(e.getKbId(), "课程知识库")
                ));
                acc.mistakeCount++;
                acc.totalWrongTimes += wrongTimes;
                acc.scoreRateSum += scoreRate;
            }
        }

        int total = entries.size();
        double masteryPct = total > 0 ? Math.round((mastered * 1000.0) / total) / 10.0 : 0.0;

        List<MistakeDtos.TypeStatDto> byType = typeStats.entrySet().stream()
                .map(en -> new MistakeDtos.TypeStatDto(en.getKey(), en.getValue()[0], en.getValue()[1]))
                .sorted(Comparator.comparingInt(MistakeDtos.TypeStatDto::count).reversed())
                .toList();

        List<MistakeDtos.WeakNodeStatDto> weakNodes = nodeAccMap.values().stream()
                .map(acc -> new MistakeDtos.WeakNodeStatDto(
                        acc.nodeId,
                        acc.nodeTitle,
                        acc.kbId,
                        acc.kbName,
                        acc.mistakeCount,
                        acc.totalWrongTimes,
                        Math.round((acc.scoreRateSum / Math.max(1, acc.mistakeCount)) * 1000.0) / 10.0
                ))
                .sorted(Comparator.comparingInt(MistakeDtos.WeakNodeStatDto::mistakeCount).reversed()
                        .thenComparingInt(MistakeDtos.WeakNodeStatDto::totalWrongTimes).reversed())
                .limit(8)
                .toList();

        List<MistakeDtos.KbStatDto> byKb = kbStats.entrySet().stream()
                .map(en -> new MistakeDtos.KbStatDto(
                        String.valueOf(en.getKey()),
                        kbNames.getOrDefault(en.getKey(), "课程知识库"),
                        en.getValue()[0],
                        en.getValue()[1]
                ))
                .sorted(Comparator.comparingInt(MistakeDtos.KbStatDto::mistakeCount).reversed())
                .toList();

        return new MistakeDtos.MistakeStatsResponse(
                total, unmastered, reviewing, mastered, masteryPct, byType, weakNodes, byKb
        );
    }

    /**
     * 更新错题掌握状态或个人复盘笔记。
     */
    @Transactional
    public MistakeDtos.MistakeEntryResponse updateMistake(
            AuthenticatedUser currentUser,
            Long mistakeId,
            MistakeDtos.UpdateMistakeRequest request
    ) {
        MistakeBookEntry entry = requireOwnedMistake(currentUser, mistakeId);
        if (request.masteryStatus() != null && !request.masteryStatus().isBlank()) {
            String next = request.masteryStatus().trim().toUpperCase(Locale.ROOT);
            if (!VALID_MASTERY.contains(next)) {
                throw BusinessException.badRequest(40061, "掌握状态仅支持 UNMASTERED / REVIEWING / MASTERED");
            }
            entry.setMasteryStatus(next);
        }
        if (request.userNote() != null) {
            entry.setUserNote(request.userNote().trim());
        }
        mistakeBookMapper.updateById(entry);

        ExamAttemptDtos.SnapshotQuestion sq = parseSnapshotQuestion(entry.getQuestionSnapshotJson());
        List<String> nodeIds = parseStringList(entry.getKnowledgeNodeIdsJson());
        return toMistakeResponse(entry, sq, nodeIds, loadKbNameMap(List.of(entry)), loadNodeTitleMap(List.of(entry)));
    }

    /**
     * 错题本内即时重练：客观题实时自动判分并晋升掌握度，主观题记录重练并供自查。
     */
    @Transactional
    public MistakeDtos.PracticeMistakeResponse practiceMistake(
            AuthenticatedUser currentUser,
            Long mistakeId,
            MistakeDtos.PracticeMistakeRequest request
    ) {
        MistakeBookEntry entry = requireOwnedMistake(currentUser, mistakeId);
        ExamAttemptDtos.SnapshotQuestion sq = parseSnapshotQuestion(entry.getQuestionSnapshotJson());
        String type = sq.questionType() != null ? sq.questionType().toUpperCase(Locale.ROOT) : "";
        LocalDateTime now = LocalDateTime.now();

        boolean objective = ExamGradingService.OBJECTIVE_TYPES.contains(type);
        int isCorrect;
        double earnedScore;
        String feedback;

        if (objective) {
            ExamGradingService.ObjectiveGradeResult res = ExamGradingService.evaluateObjective(
                    sq, request.userAnswer(), "HALF_ON_PARTIAL"
            );
            isCorrect = res.isCorrect();
            earnedScore = res.score();
            feedback = res.detail().deductionReason();
        } else {
            boolean selfOk = Boolean.TRUE.equals(request.selfMarkedCorrect());
            isCorrect = selfOk ? 1 : 0;
            earnedScore = selfOk ? sq.score() : 0.0;
            feedback = selfOk ? "已完成主观题自查并确认掌握" : "已记录本次主观题重练，建议对照得分点继续巩固";
        }

        int nextPractice = (entry.getPracticeCount() != null ? entry.getPracticeCount() : 0) + 1;
        entry.setPracticeCount(nextPractice);
        entry.setLastPracticedAt(now);
        entry.setLastScore(BigDecimal.valueOf(earnedScore));
        if (isCorrect == 1) {
            if (MASTERY_UNMASTERED.equals(entry.getMasteryStatus())) {
                entry.setMasteryStatus(MASTERY_REVIEWING);
            } else if (MASTERY_REVIEWING.equals(entry.getMasteryStatus())) {
                entry.setMasteryStatus(MASTERY_MASTERED);
            }
        } else {
            entry.setWrongCount((entry.getWrongCount() != null ? entry.getWrongCount() : 1) + 1);
            entry.setLastWrongAt(now);
            entry.setMasteryStatus(MASTERY_UNMASTERED);
        }
        mistakeBookMapper.updateById(entry);

        return new MistakeDtos.PracticeMistakeResponse(
                String.valueOf(entry.getId()),
                objective,
                isCorrect,
                earnedScore,
                sq.score(),
                feedback,
                entry.getMasteryStatus(),
                nextPractice,
                sq.standardAnswer(),
                sq.analysis()
        );
    }

    /**
     * 一键生成错题专项练习卷（直接基于不可变快照创建 PUBLISHED 试卷并开考，0 模型消耗）。
     */
    @Transactional
    public MistakeDtos.GeneratePracticePaperResponse generatePracticePaper(
            AuthenticatedUser currentUser,
            MistakeDtos.GeneratePracticePaperRequest request
    ) {
        int limit = request != null && request.maxQuestions() != null ? request.maxQuestions() : 10;
        List<MistakeBookEntry> selected = new ArrayList<>();

        if (request != null && request.mistakeIds() != null && !request.mistakeIds().isEmpty()) {
            List<Long> ids = request.mistakeIds().stream()
                    .map(this::parseOptionalId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            if (!ids.isEmpty()) {
                List<MistakeBookEntry> fetched = mistakeBookMapper.selectList(
                        new LambdaQueryWrapper<MistakeBookEntry>()
                                .eq(MistakeBookEntry::getUserId, currentUser.userId())
                                .in(MistakeBookEntry::getId, ids)
                );
                selected.addAll(fetched);
            }
        } else {
            Long kbId = parseOptionalId(request != null ? request.kbId() : null);
            String nodeId = request != null && request.kbNodeId() != null && !request.kbNodeId().isBlank()
                    ? request.kbNodeId().trim()
                    : null;
            String mastery = request != null && request.masteryStatus() != null && !request.masteryStatus().isBlank()
                    ? request.masteryStatus().trim().toUpperCase(Locale.ROOT)
                    : null;

            LambdaQueryWrapper<MistakeBookEntry> q = new LambdaQueryWrapper<MistakeBookEntry>()
                    .eq(MistakeBookEntry::getUserId, currentUser.userId())
                    .orderByDesc(MistakeBookEntry::getWrongCount)
                    .orderByDesc(MistakeBookEntry::getLastWrongAt);
            if (kbId != null) q.eq(MistakeBookEntry::getKbId, kbId);
            if (mastery != null && !"ALL".equals(mastery)) {
                q.eq(MistakeBookEntry::getMasteryStatus, mastery);
            } else {
                q.ne(MistakeBookEntry::getMasteryStatus, MASTERY_MASTERED);
            }
            for (MistakeBookEntry e : mistakeBookMapper.selectList(q)) {
                if (nodeId != null && !parseStringList(e.getKnowledgeNodeIdsJson()).contains(nodeId)) {
                    continue;
                }
                selected.add(e);
                if (selected.size() >= limit) break;
            }
        }

        if (selected.isEmpty()) {
            throw BusinessException.badRequest(40060, "当前没有可用于生成专项练习卷的错题，请先勾选错题或调整筛选条件");
        }
        if (selected.size() > 30) {
            selected = selected.subList(0, 30);
        }

        Long primaryKbId = selected.get(0).getKbId();
        int duration = request != null && request.durationMinutes() != null
                ? request.durationMinutes()
                : Math.max(15, Math.min(90, selected.size() * 5));
        String paperTitle = request != null && request.title() != null && !request.title().isBlank()
                ? request.title().trim()
                : "错题专项巩固练习卷（" + selected.size() + " 题）";

        double totalScore = 0.0;
        List<ExamAttemptDtos.SnapshotQuestion> snapshots = new ArrayList<>();
        for (MistakeBookEntry e : selected) {
            ExamAttemptDtos.SnapshotQuestion sq = parseSnapshotQuestion(e.getQuestionSnapshotJson());
            snapshots.add(sq);
            totalScore += sq.score();
        }
        totalScore = Math.round(totalScore * 10.0) / 10.0;

        ExamPaper paper = new ExamPaper();
        paper.setUserId(currentUser.userId());
        paper.setKbId(primaryKbId);
        paper.setTitle(paperTitle);
        paper.setDescription("由错题本一键生成的薄弱点专项巩固练习卷");
        paper.setStatus("PUBLISHED");
        paper.setGenerationMode("BANK_ONLY");
        paper.setMultiChoicePolicy("HALF_ON_PARTIAL");
        paper.setConfigJson(toJson(Map.of("source", "MISTAKE_BOOK", "mistakeCount", selected.size())));
        paper.setTotalScore(BigDecimal.valueOf(totalScore));
        paper.setQuestionCount(selected.size());
        paper.setDurationMinutes(duration);
        paper.setExamScope("PERSONAL");
        paper.setAnswerReleasePolicy("IMMEDIATE_AFTER_SUBMIT");
        paper.setDeleted(0);
        paperMapper.insert(paper);

        for (int i = 0; i < snapshots.size(); i++) {
            ExamAttemptDtos.SnapshotQuestion sq = snapshots.get(i);
            ExamPaperQuestion pq = new ExamPaperQuestion();
            pq.setPaperId(paper.getId());
            pq.setBankQuestionId(parseOptionalId(sq.bankQuestionId()));
            pq.setOrderNo(i + 1);
            pq.setQuestionType(sq.questionType());
            pq.setDifficulty(sq.difficulty() != null ? sq.difficulty() : "MEDIUM");
            pq.setScore(BigDecimal.valueOf(sq.score()));
            pq.setStem(sq.stem());
            pq.setOptionsJson(toJson(sq.options() != null ? sq.options() : List.of()));
            pq.setStandardAnswerJson(toJson(sq.standardAnswer()));
            pq.setAnalysis(sq.analysis() != null ? sq.analysis() : "");
            pq.setScoringRubricJson(toJson(sq.scoringRubric() != null ? sq.scoringRubric() : List.of()));
            pq.setKnowledgeNodeIdsJson(toJson(sq.knowledgeNodeIds() != null ? sq.knowledgeNodeIds() : List.of()));
            pq.setSourceAnchorsJson(toJson(sq.sourceAnchors() != null ? sq.sourceAnchors() : List.of()));
            pq.setSourceOrigin("QUESTION_BANK");
            pq.setConsistencyStatus("PASSED");
            pq.setConsistencyNotes("来自错题本不可变快照");
            paperQuestionMapper.insert(pq);
        }

        ExamAttemptDtos.TakingAttemptResponse started = examAttemptService.startOrResumeAttempt(currentUser, paper.getId());
        return new MistakeDtos.GeneratePracticePaperResponse(
                String.valueOf(paper.getId()),
                started.attemptId(),
                paper.getTitle(),
                selected.size(),
                totalScore
        );
    }

    /**
     * 错题本一键发起 AI 深度诊断会话（REQ-005：自动绑定 EXAM_QUESTION + 知识库 + 知识节点 + 完整试题上下文）。
     */
    @Transactional
    public MistakeDtos.AiDiagnoseSessionResponse createAiDiagnoseFromMistake(
            AuthenticatedUser currentUser,
            Long mistakeId
    ) {
        MistakeBookEntry entry = requireOwnedMistake(currentUser, mistakeId);
        ExamAttemptDtos.SnapshotQuestion sq = parseSnapshotQuestion(entry.getQuestionSnapshotJson());
        Object lastUserAnswer = parseJsonAny(entry.getLastUserAnswerJson());
        ExamGradingDtos.GradingDetailDto detail = parseGradingDetail(entry.getLastGradingDetailJson());
        double lastScore = entry.getLastScore() != null ? entry.getLastScore().doubleValue() : 0.0;
        return buildAndInsertDiagnosisSession(currentUser, entry.getKbId(), entry.getQuestionId(), sq, lastUserAnswer, lastScore, detail);
    }

    /**
     * 批改报告单题一键发起 AI 深度诊断会话（严守红线：IN_PROGRESS 尚未交卷禁止触发，403/40343）。
     */
    @Transactional
    public MistakeDtos.AiDiagnoseSessionResponse createAiDiagnoseFromAttemptQuestion(
            AuthenticatedUser currentUser,
            Long attemptId,
            Long questionId
    ) {
        ExamAttempt attempt = attemptMapper.selectById(attemptId);
        if (attempt == null) {
            throw BusinessException.notFound(40441, "答题记录不存在");
        }
        if (!Objects.equals(attempt.getUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40341, "无权访问他人的答题记录");
        }
        if (ExamAttemptService.STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.forbidden(40343, "尚未交卷，考前严禁发起试题 AI 解析诊断");
        }
        // P0-1: 工作组统考未达到答案公开策略时，严禁考生借 AI 诊断接口提前套取标准答案与解析
        if ("GROUP".equalsIgnoreCase(attempt.getExamScope())) {
            String policy = attempt.getAnswerReleasePolicy();
            if ("MANUAL".equalsIgnoreCase(policy)) {
                throw BusinessException.forbidden(40344, "该工作组统考设置为管理员手动公开答案，当前暂不可发起试题 AI 解析诊断");
            }
            if ("AFTER_DEADLINE".equalsIgnoreCase(policy)) {
                ExamPaper paper = paperMapper.selectById(attempt.getPaperId());
                if (paper != null && paper.getDeadlineAt() != null && LocalDateTime.now().isBefore(paper.getDeadlineAt())) {
                    throw BusinessException.forbidden(40344, "该工作组统考设置为截止后统一公开答案，截止前暂不可发起试题 AI 解析诊断");
                }
            }
        }

        ExamAttemptDtos.PaperSnapshot snapshot = parsePaperSnapshot(attempt.getPaperSnapshotJson());
        ExamAttemptDtos.SnapshotQuestion targetSq = snapshot.questions().stream()
                .filter(q -> String.valueOf(questionId).equals(q.questionId()))
                .findFirst()
                .orElseThrow(() -> BusinessException.notFound(40441, "该答卷快照中不存在目标题目"));

        ExamAttemptAnswer ans = attemptAnswerMapper.selectOne(
                new LambdaQueryWrapper<ExamAttemptAnswer>()
                        .eq(ExamAttemptAnswer::getAttemptId, attemptId)
                        .eq(ExamAttemptAnswer::getQuestionId, questionId)
        );
        Object userAnswer = ans != null ? parseJsonAny(ans.getUserAnswerJson()) : null;
        double score = ans != null && ans.getFinalScore() != null ? ans.getFinalScore().doubleValue() : 0.0;
        ExamGradingDtos.GradingDetailDto detail = ans != null ? parseGradingDetail(ans.getGradingDetailJson()) : null;

        return buildAndInsertDiagnosisSession(currentUser, attempt.getKbId(), questionId, targetSq, userAnswer, score, detail);
    }

    /**
     * 从错题本移出（逻辑删除，强校验所有权）。
     */
    @Transactional
    public void deleteMistake(AuthenticatedUser currentUser, Long mistakeId) {
        MistakeBookEntry entry = requireOwnedMistake(currentUser, mistakeId);
        mistakeBookMapper.deleteById(entry.getId());
    }

    // ==================== Internal Helpers ====================

    private MistakeDtos.AiDiagnoseSessionResponse buildAndInsertDiagnosisSession(
            AuthenticatedUser currentUser,
            Long kbId,
            Long questionId,
            ExamAttemptDtos.SnapshotQuestion sq,
            Object userAnswer,
            double earnedScore,
            ExamGradingDtos.GradingDetailDto gradingDetail
    ) {
        // 解析可用知识库与首个关联知识节点（若原知识库或节点已被用户删改，平滑降级不报错）
        Long validKbId = null;
        if (kbId != null) {
            KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
            boolean readable = kb != null && (Objects.equals(kb.getOwnerUserId(), currentUser.userId())
                    || (kbPermissionService != null && kbPermissionService.resolveAccessLevel(currentUser, kb).atLeast(KbPermissionService.AccessLevel.READ)));
            if (readable) {
                validKbId = kb.getId();
            }
        }
        Long validNodeId = null;
        if (validKbId != null && sq.knowledgeNodeIds() != null && !sq.knowledgeNodeIds().isEmpty()) {
            Long candidateNode = parseOptionalId(sq.knowledgeNodeIds().get(0));
            if (candidateNode != null) {
                KbNode node = kbNodeMapper.selectById(candidateNode);
                if (node != null && Objects.equals(node.getKbId(), validKbId)) {
                    validNodeId = node.getId();
                }
            }
        }

        String stemPreview = sq.stem() != null ? sq.stem().replaceAll("\\s+", " ").trim() : "试题";
        String title = "错题诊断 · " + (stemPreview.length() > 26 ? stemPreview.substring(0, 26) + "…" : stemPreview);

        ChatSession session = new ChatSession();
        session.setUserId(currentUser.userId());
        session.setTitle(title);
        session.setContextType("EXAM_QUESTION");
        session.setKbId(validKbId);
        session.setKbNodeId(validNodeId);
        session.setExamQuestionId(questionId);
        session.setStrictKbMode(0);
        session.setIsArchived(0);
        chatSessionMapper.insert(session);

        String prompt = buildDiagnosisPrompt(sq, userAnswer, earnedScore, gradingDetail);
        return new MistakeDtos.AiDiagnoseSessionResponse(
                String.valueOf(session.getId()),
                session.getTitle(),
                validKbId != null ? String.valueOf(validKbId) : null,
                validNodeId != null ? String.valueOf(validNodeId) : null,
                prompt
        );
    }

    private String buildDiagnosisPrompt(
            ExamAttemptDtos.SnapshotQuestion sq,
            Object userAnswer,
            double earnedScore,
            ExamGradingDtos.GradingDetailDto detail
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("请作为我的专属课程助教，结合课程知识库原文，对以下错题/试题进行深度剖析与辅导：\n\n");
        sb.append("【题型与分值】").append(sq.questionType()).append(" / 难度 ").append(sq.difficulty())
                .append(" / 得分 ").append(earnedScore).append(" / ").append(sq.score()).append(" 分\n");
        sb.append("【题干】").append(sq.stem()).append("\n");
        if (sq.options() != null && !sq.options().isEmpty()) {
            sb.append("【选项】");
            for (ExamDtos.QuestionOptionDto opt : sq.options()) {
                sb.append(opt.key()).append(". ").append(opt.text()).append("；");
            }
            sb.append("\n");
        }
        sb.append("【我的作答】").append(formatReadableValue(userAnswer)).append("\n");
        sb.append("【标准答案】").append(formatReadableValue(sq.standardAnswer())).append("\n");
        if (sq.analysis() != null && !sq.analysis().isBlank()) {
            sb.append("【参考解析】").append(sq.analysis()).append("\n");
        }
        if (sq.scoringRubric() != null && !sq.scoringRubric().isEmpty()) {
            sb.append("【评分标准】");
            for (ExamDtos.RubricPointDto rp : sq.scoringRubric()) {
                sb.append(rp.point()).append("(").append(rp.score()).append("分)；");
            }
            sb.append("\n");
        }
        if (detail != null && detail.deductionReason() != null && !detail.deductionReason().isBlank()) {
            sb.append("【批改扣分诊断】").append(detail.deductionReason()).append("\n");
        }
        if (sq.sourceAnchors() != null && !sq.sourceAnchors().isEmpty()) {
            sb.append("【原文来源】");
            for (ExamDtos.QuestionSourceAnchorDto a : sq.sourceAnchors()) {
                sb.append("《").append(a.filename()).append("》");
                if (a.pageNo() != null) sb.append("第").append(a.pageNo()).append("页");
                sb.append("；");
            }
            sb.append("\n");
        }
        sb.append("\n请分点帮我解答：\n")
                .append("1. 我这道题失分或容易混淆的根因是什么？\n")
                .append("2. 结合课程知识点给出清晰易懂的正确推导/解题思路；\n")
                .append("3. 帮我总结 1~2 条防踩坑记忆要点，并出一道举一反三的同类小练习。");
        return sb.toString();
    }

    private MistakeBookEntry requireOwnedMistake(AuthenticatedUser currentUser, Long mistakeId) {
        MistakeBookEntry entry = mistakeBookMapper.selectById(mistakeId);
        if (entry == null) {
            throw BusinessException.notFound(40460, "错题记录不存在或已移除");
        }
        if (!Objects.equals(entry.getUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40350, "无权访问他人的错题本记录");
        }
        return entry;
    }

    private MistakeDtos.MistakeEntryResponse toMistakeResponse(
            MistakeBookEntry e,
            ExamAttemptDtos.SnapshotQuestion sq,
            List<String> nodeIds,
            Map<Long, String> kbNames,
            Map<String, String> nodeTitles
    ) {
        List<MistakeDtos.NodeTagDto> nodeTags = nodeIds.stream()
                .map(nid -> new MistakeDtos.NodeTagDto(nid, nodeTitles.getOrDefault(nid, "知识节点 #" + nid)))
                .toList();
        return new MistakeDtos.MistakeEntryResponse(
                String.valueOf(e.getId()),
                String.valueOf(e.getKbId()),
                kbNames.getOrDefault(e.getKbId(), "课程知识库"),
                e.getPaperId() != null ? String.valueOf(e.getPaperId()) : null,
                String.valueOf(e.getAttemptId()),
                String.valueOf(e.getQuestionId()),
                e.getQuestionType(),
                e.getDifficulty(),
                e.getMasteryStatus(),
                e.getWrongCount() != null ? e.getWrongCount() : 1,
                e.getPracticeCount() != null ? e.getPracticeCount() : 0,
                e.getLastScore() != null ? e.getLastScore().doubleValue() : 0.0,
                e.getMaxScore() != null ? e.getMaxScore().doubleValue() : sq.score(),
                sq.stem(),
                sq.options() != null ? sq.options() : List.of(),
                sq.blankCount(),
                parseJsonAny(e.getLastUserAnswerJson()),
                sq.standardAnswer(),
                sq.analysis() != null ? sq.analysis() : "",
                sq.scoringRubric() != null ? sq.scoringRubric() : List.of(),
                sq.sourceAnchors() != null ? sq.sourceAnchors() : List.of(),
                nodeTags,
                parseGradingDetail(e.getLastGradingDetailJson()),
                e.getUserNote() != null ? e.getUserNote() : "",
                e.getLastWrongAt(),
                e.getLastPracticedAt()
        );
    }

    private Map<Long, String> loadKbNameMap(List<MistakeBookEntry> entries) {
        Set<Long> kbIds = new HashSet<>();
        for (MistakeBookEntry e : entries) {
            if (e.getKbId() != null) kbIds.add(e.getKbId());
        }
        Map<Long, String> map = new HashMap<>();
        if (kbIds.isEmpty()) return map;
        for (KnowledgeBase kb : knowledgeBaseMapper.selectBatchIds(kbIds)) {
            map.put(kb.getId(), kb.getName());
        }
        return map;
    }

    private Map<String, String> loadNodeTitleMap(List<MistakeBookEntry> entries) {
        Set<Long> nodeIds = new HashSet<>();
        for (MistakeBookEntry e : entries) {
            for (String s : parseStringList(e.getKnowledgeNodeIdsJson())) {
                Long id = parseOptionalId(s);
                if (id != null) nodeIds.add(id);
            }
        }
        Map<String, String> map = new HashMap<>();
        if (nodeIds.isEmpty()) return map;
        for (KbNode node : kbNodeMapper.selectBatchIds(nodeIds)) {
            map.put(String.valueOf(node.getId()), node.getTitle());
        }
        return map;
    }

    static String computeFingerprint(Long kbId, String questionType, String stem) {
        String normalized = (kbId != null ? kbId : 0L) + "|"
                + (questionType != null ? questionType.trim().toUpperCase(Locale.ROOT) : "") + "|"
                + (stem != null ? stem.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT) : "");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            return Integer.toHexString(normalized.hashCode());
        }
    }

    private String formatReadableValue(Object val) {
        if (val == null) return "（未作答）";
        if (val instanceof Collection<?> col) {
            List<String> parts = new ArrayList<>();
            for (Object o : col) parts.add(String.valueOf(o));
            return parts.isEmpty() ? "（未作答）" : String.join("、", parts);
        }
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? "（未作答）" : s;
    }

    private Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private ExamAttemptDtos.SnapshotQuestion parseSnapshotQuestion(String json) {
        try {
            return objectMapper.readValue(json, ExamAttemptDtos.SnapshotQuestion.class);
        } catch (Exception ex) {
            throw BusinessException.internalError("解析错题不可变快照失败");
        }
    }

    private ExamAttemptDtos.PaperSnapshot parsePaperSnapshot(String json) {
        try {
            return objectMapper.readValue(json, ExamAttemptDtos.PaperSnapshot.class);
        } catch (Exception ex) {
            throw BusinessException.internalError("解析答卷快照失败");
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

    private List<String> parseStringList(String json) {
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
            throw BusinessException.internalError("序列化错题数据失败");
        }
    }

    private static final class WeakNodeAcc {
        final String nodeId;
        final String nodeTitle;
        final String kbId;
        final String kbName;
        int mistakeCount = 0;
        int totalWrongTimes = 0;
        double scoreRateSum = 0.0;

        WeakNodeAcc(String nodeId, String nodeTitle, String kbId, String kbName) {
            this.nodeId = nodeId;
            this.nodeTitle = nodeTitle;
            this.kbId = kbId;
            this.kbName = kbName;
        }
    }
}
