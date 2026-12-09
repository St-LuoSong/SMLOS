package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.dto.DashboardDtos;
import com.smlos.core.entity.ChatSession;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamAttemptAnswer;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.MistakeBookEntry;
import com.smlos.core.mapper.ChatSessionMapper;
import com.smlos.core.mapper.ExamAttemptAnswerMapper;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.MistakeBookMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
import java.util.stream.Collectors;

/**
 * 真实聚合学习诊断与看板分析服务（TASK-017 / REQ-004 & REQ-005）。
 * 严禁任何静态假数据，全部指标基于当前用户真实业务库数据聚合计算。
 */
@Service
public class LearningDiagnosisService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("MM-dd");
    private static final Map<String, String> QUESTION_TYPE_LABELS = new LinkedHashMap<>();

    static {
        QUESTION_TYPE_LABELS.put("SINGLE_CHOICE", "单选题");
        QUESTION_TYPE_LABELS.put("MULTI_CHOICE", "多选题");
        QUESTION_TYPE_LABELS.put("TRUE_FALSE", "判断题");
        QUESTION_TYPE_LABELS.put("FILL_BLANK", "填空题");
        QUESTION_TYPE_LABELS.put("SHORT_ANSWER", "简答题");
        QUESTION_TYPE_LABELS.put("CALCULATION", "计算题");
        QUESTION_TYPE_LABELS.put("COMPREHENSIVE", "综合分析题");
    }

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbSourceFileMapper sourceFileMapper;
    private final KbNodeMapper kbNodeMapper;
    private final ExamAttemptMapper examAttemptMapper;
    private final ExamAttemptAnswerMapper examAttemptAnswerMapper;
    private final MistakeBookMapper mistakeBookEntryMapper;
    private final ChatSessionMapper chatSessionMapper;
    private final KbPermissionService kbPermissionService;
    private final ObjectMapper objectMapper;

    public LearningDiagnosisService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbSourceFileMapper sourceFileMapper,
            KbNodeMapper kbNodeMapper,
            ExamAttemptMapper examAttemptMapper,
            ExamAttemptAnswerMapper examAttemptAnswerMapper,
            MistakeBookMapper mistakeBookEntryMapper,
            ChatSessionMapper chatSessionMapper,
            KbPermissionService kbPermissionService,
            ObjectMapper objectMapper
    ) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.sourceFileMapper = sourceFileMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.examAttemptMapper = examAttemptMapper;
        this.examAttemptAnswerMapper = examAttemptAnswerMapper;
        this.mistakeBookEntryMapper = mistakeBookEntryMapper;
        this.chatSessionMapper = chatSessionMapper;
        this.kbPermissionService = kbPermissionService;
        this.objectMapper = objectMapper;
    }

    public DashboardDtos.LearningDiagnosisResponse getLearningDiagnosis(AuthenticatedUser currentUser, int days) {
        int safeDays = Math.max(7, Math.min(180, days));
        Long userId = currentUser.userId();
        LocalDateTime cutoff = LocalDateTime.now().minusDays(safeDays);

        // 1. 知识库体量（自有 + 共享给我）
        List<KnowledgeBase> ownedKbs = knowledgeBaseMapper.selectList(
                new LambdaQueryWrapper<KnowledgeBase>().eq(KnowledgeBase::getOwnerUserId, userId)
        );
        Set<Long> ownedKbIds = ownedKbs.stream().map(KnowledgeBase::getId).collect(Collectors.toSet());
        Map<Long, KbPermissionService.AccessLevel> sharedAccessMap = kbPermissionService.resolveSharedKbAccessMap(userId);
        Set<Long> sharedOnlyIds = sharedAccessMap.keySet().stream()
                .filter(id -> !ownedKbIds.contains(id))
                .collect(Collectors.toSet());
        List<KnowledgeBase> sharedKbs = sharedOnlyIds.isEmpty()
                ? List.of()
                : knowledgeBaseMapper.selectByIds(sharedOnlyIds);

        Set<Long> accessibleKbIds = new HashSet<>(ownedKbIds);
        sharedKbs.forEach(kb -> accessibleKbIds.add(kb.getId()));
        Map<Long, KnowledgeBase> kbMap = new HashMap<>();
        ownedKbs.forEach(kb -> kbMap.put(kb.getId(), kb));
        sharedKbs.forEach(kb -> kbMap.put(kb.getId(), kb));

        long parsedDocCount = 0L;
        long nodeCount = 0L;
        if (!accessibleKbIds.isEmpty()) {
            Long fCnt = sourceFileMapper.selectCount(
                    new LambdaQueryWrapper<KbSourceFile>()
                            .in(KbSourceFile::getKbId, accessibleKbIds)
                            .eq(KbSourceFile::getStage1Status, "COMPLETED")
            );
            Long nCnt = kbNodeMapper.selectCount(
                    new LambdaQueryWrapper<KbNode>().in(KbNode::getKbId, accessibleKbIds)
            );
            parsedDocCount = fCnt != null ? fCnt : 0L;
            nodeCount = nCnt != null ? nCnt : 0L;
        }

        // 2. 测验成绩趋势与均分
        List<ExamAttempt> gradedAttempts = examAttemptMapper.selectList(
                new LambdaQueryWrapper<ExamAttempt>()
                        .eq(ExamAttempt::getUserId, userId)
                        .eq(ExamAttempt::getStatus, ExamAttemptService.STATUS_GRADED)
                        .orderByAsc(ExamAttempt::getSubmittedAt)
                        .orderByAsc(ExamAttempt::getUpdatedAt)
        );
        List<ExamAttempt> recentGraded = gradedAttempts.stream()
                .filter(a -> {
                    LocalDateTime ts = a.getSubmittedAt() != null ? a.getSubmittedAt() : a.getUpdatedAt();
                    return ts == null || !ts.isBefore(cutoff);
                })
                .toList();

        List<DashboardDtos.ScoreTrendPointDto> scoreTrend = new ArrayList<>();
        double accSum = 0.0;
        int accCount = 0;
        for (ExamAttempt att : recentGraded) {
            double maxScore = att.getMaxScore() != null ? att.getMaxScore().doubleValue() : 0.0;
            double earned = att.getTotalScore() != null ? att.getTotalScore().doubleValue() : 0.0;
            double pct = maxScore > 0 ? round1((earned / maxScore) * 100.0) : 0.0;
            LocalDateTime ts = att.getSubmittedAt() != null ? att.getSubmittedAt() : att.getUpdatedAt();
            scoreTrend.add(new DashboardDtos.ScoreTrendPointDto(
                    String.valueOf(att.getId()),
                    att.getPaperTitle() != null ? att.getPaperTitle() : "在线自测试卷",
                    ts != null ? DATE_FMT.format(ts) : "--",
                    round1(earned),
                    round1(maxScore),
                    pct
            ));
            if (maxScore > 0) {
                accSum += pct;
                accCount++;
            }
        }
        if (scoreTrend.size() > 16) {
            scoreTrend = scoreTrend.subList(scoreTrend.size() - 16, scoreTrend.size());
        }
        double avgAccuracy = accCount > 0 ? round1(accSum / accCount) : 0.0;

        // 3. 七大题型得分率分布
        List<DashboardDtos.QuestionTypeStatDto> typeStats = computeQuestionTypeStats(gradedAttempts);

        // 4. 错题本掌握度分布 + 薄弱知识点 Top 8
        List<MistakeBookEntry> mistakes = mistakeBookEntryMapper.selectList(
                new LambdaQueryWrapper<MistakeBookEntry>().eq(MistakeBookEntry::getUserId, userId)
        );
        int unmastered = 0;
        int reviewing = 0;
        int mastered = 0;
        Map<Long, int[]> weakNodeCounter = new HashMap<>(); // [mistakeCount, totalWrongTimes]
        Map<Long, Long> weakNodeKb = new HashMap<>();

        for (MistakeBookEntry m : mistakes) {
            String st = m.getMasteryStatus() != null ? m.getMasteryStatus().toUpperCase(Locale.ROOT) : "UNMASTERED";
            if ("MASTERED".equals(st)) {
                mastered++;
            } else if ("REVIEWING".equals(st)) {
                reviewing++;
            } else {
                unmastered++;
            }
            if (!"MASTERED".equals(st)) {
                int wrongs = m.getWrongCount() != null && m.getWrongCount() > 0 ? m.getWrongCount() : 1;
                for (Long nid : parseNodeIds(m.getKnowledgeNodeIdsJson())) {
                    int[] arr = weakNodeCounter.computeIfAbsent(nid, k -> new int[2]);
                    arr[0] += 1;
                    arr[1] += wrongs;
                    if (m.getKbId() != null) {
                        weakNodeKb.putIfAbsent(nid, m.getKbId());
                    }
                }
            }
        }

        List<DashboardDtos.WeakKnowledgeNodeDto> weakNodes = buildWeakNodes(weakNodeCounter, weakNodeKb, kbMap);
        int totalMistakes = mistakes.size();
        double masteryPct = totalMistakes > 0 ? round1((mastered * 100.0) / totalMistakes) : 0.0;

        // 5. 工作组与近期 AI 互动
        int workgroupCount = kbPermissionService.listUserGroupIds(userId).size();
        Long recentChats = chatSessionMapper.selectCount(
                new LambdaQueryWrapper<ChatSession>()
                        .eq(ChatSession::getUserId, userId)
                        .ge(ChatSession::getUpdatedAt, LocalDateTime.now().minusDays(7))
        );

        DashboardDtos.KpiOverviewDto kpi = new DashboardDtos.KpiOverviewDto(
                accessibleKbIds.size(),
                ownedKbs.size(),
                sharedKbs.size(),
                parsedDocCount,
                nodeCount,
                gradedAttempts.size(),
                avgAccuracy,
                totalMistakes,
                mastered,
                masteryPct,
                workgroupCount,
                recentChats != null ? recentChats.intValue() : 0
        );

        List<DashboardDtos.RecentActivityDto> activities = buildRecentActivities(userId, gradedAttempts, ownedKbs);

        return new DashboardDtos.LearningDiagnosisResponse(
                kpi,
                scoreTrend,
                typeStats,
                new DashboardDtos.MistakeMasteryDistDto(unmastered, reviewing, mastered),
                weakNodes,
                activities
        );
    }

    private List<DashboardDtos.QuestionTypeStatDto> computeQuestionTypeStats(List<ExamAttempt> gradedAttempts) {
        if (gradedAttempts.isEmpty()) {
            return List.of();
        }
        List<Long> attemptIds = gradedAttempts.stream().map(ExamAttempt::getId).toList();
        List<ExamAttemptAnswer> answers = examAttemptAnswerMapper.selectList(
                new LambdaQueryWrapper<ExamAttemptAnswer>().in(ExamAttemptAnswer::getAttemptId, attemptIds)
        );
        Map<String, double[]> statMap = new LinkedHashMap<>(); // [count, earnedSum, maxSum]
        for (ExamAttemptAnswer a : answers) {
            String qt = a.getQuestionType() != null ? a.getQuestionType().toUpperCase(Locale.ROOT) : "OTHER";
            double max = a.getMaxScore() != null ? a.getMaxScore().doubleValue() : 0.0;
            double earned = a.getFinalScore() != null ? a.getFinalScore().doubleValue() : 0.0;
            if (max <= 0) continue;
            double[] acc = statMap.computeIfAbsent(qt, k -> new double[3]);
            acc[0] += 1;
            acc[1] += earned;
            acc[2] += max;
        }

        List<DashboardDtos.QuestionTypeStatDto> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : QUESTION_TYPE_LABELS.entrySet()) {
            double[] acc = statMap.get(entry.getKey());
            if (acc == null || acc[0] <= 0) continue;
            double rate = acc[2] > 0 ? round1((acc[1] / acc[2]) * 100.0) : 0.0;
            out.add(new DashboardDtos.QuestionTypeStatDto(
                    entry.getKey(),
                    entry.getValue(),
                    (int) acc[0],
                    rate
            ));
        }
        return out;
    }

    private List<DashboardDtos.WeakKnowledgeNodeDto> buildWeakNodes(
            Map<Long, int[]> counter,
            Map<Long, Long> nodeKbMap,
            Map<Long, KnowledgeBase> kbMap
    ) {
        if (counter.isEmpty()) return List.of();
        List<Map.Entry<Long, int[]>> sorted = counter.entrySet().stream()
                .sorted(Comparator.<Map.Entry<Long, int[]>>comparingInt(e -> e.getValue()[1])
                        .thenComparingInt(e -> e.getValue()[0])
                        .reversed())
                .limit(8)
                .toList();

        Set<Long> nodeIds = sorted.stream().map(Map.Entry::getKey).collect(Collectors.toSet());
        Map<Long, KbNode> nodeMap = new HashMap<>();
        for (KbNode node : kbNodeMapper.selectByIds(nodeIds)) {
            nodeMap.put(node.getId(), node);
        }

        List<DashboardDtos.WeakKnowledgeNodeDto> out = new ArrayList<>();
        for (Map.Entry<Long, int[]> entry : sorted) {
            Long nid = entry.getKey();
            KbNode node = nodeMap.get(nid);
            Long kbId = node != null ? node.getKbId() : nodeKbMap.get(nid);
            KnowledgeBase kb = kbId != null ? kbMap.get(kbId) : null;
            out.add(new DashboardDtos.WeakKnowledgeNodeDto(
                    kbId != null ? String.valueOf(kbId) : "",
                    kb != null ? kb.getName() : "课程知识库",
                    String.valueOf(nid),
                    node != null ? node.getTitle() : "知识点 #" + nid,
                    entry.getValue()[0],
                    entry.getValue()[1]
            ));
        }
        return out;
    }

    private List<DashboardDtos.RecentActivityDto> buildRecentActivities(
            Long userId,
            List<ExamAttempt> gradedAttempts,
            List<KnowledgeBase> ownedKbs
    ) {
        List<DashboardDtos.RecentActivityDto> items = new ArrayList<>();

        gradedAttempts.stream()
                .sorted(Comparator.comparing(
                        a -> a.getSubmittedAt() != null ? a.getSubmittedAt() : a.getUpdatedAt(),
                        Comparator.nullsLast(Comparator.reverseOrder())
                ))
                .limit(4)
                .forEach(a -> {
                    double earned = a.getTotalScore() != null ? a.getTotalScore().doubleValue() : 0.0;
                    double max = a.getMaxScore() != null ? a.getMaxScore().doubleValue() : 0.0;
                    items.add(new DashboardDtos.RecentActivityDto(
                            "EXAM",
                            "完成测验：" + (a.getPaperTitle() != null ? a.getPaperTitle() : "在线自测"),
                            String.format("得分 %.1f / %.1f", earned, max),
                            "/exams/attempts/" + a.getId() + "/report",
                            a.getSubmittedAt() != null ? a.getSubmittedAt() : a.getUpdatedAt()
                    ));
                });

        ownedKbs.stream()
                .sorted(Comparator.comparing(KnowledgeBase::getLastModifiedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(3)
                .forEach(kb -> items.add(new DashboardDtos.RecentActivityDto(
                        "KB",
                        "更新知识库：" + kb.getName(),
                        kb.getCategory() != null ? kb.getCategory() : "课程知识空间",
                        "/knowledge/" + kb.getId(),
                        kb.getLastModifiedAt()
                )));

        List<ChatSession> recentSessions = chatSessionMapper.selectList(
                new LambdaQueryWrapper<ChatSession>()
                        .eq(ChatSession::getUserId, userId)
                        .orderByDesc(ChatSession::getUpdatedAt)
                        .last("LIMIT 3")
        );
        for (ChatSession cs : recentSessions) {
            items.add(new DashboardDtos.RecentActivityDto(
                    "CHAT",
                    "AI 学习答疑：" + cs.getTitle(),
                    cs.getModelName() != null ? cs.getModelName() : "RAG 知识增强问答",
                    "/assistant?sessionId=" + cs.getId(),
                    cs.getUpdatedAt()
            ));
        }

        items.sort(Comparator.comparing(DashboardDtos.RecentActivityDto::occurredAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return items.size() > 8 ? items.subList(0, 8) : items;
    }

    private List<Long> parseNodeIds(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) return Collections.emptyList();
        try {
            JsonNode arr = objectMapper.readTree(rawJson);
            if (!arr.isArray()) return Collections.emptyList();
            List<Long> ids = new ArrayList<>();
            for (JsonNode n : arr) {
                long v = n.asLong(-1L);
                if (v > 0) ids.add(v);
            }
            return ids;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    private double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
