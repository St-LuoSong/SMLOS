package com.smlos.core.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class DashboardDtos {

    private DashboardDtos() {
    }

    public record KpiOverviewDto(
            int totalKnowledgeBases,
            int ownedKnowledgeBases,
            int sharedKnowledgeBases,
            long parsedDocumentCount,
            long knowledgeNodeCount,
            int completedExamCount,
            double averageAccuracyPercent,
            int totalAnsweredCount,
            Double accuracyDeltaPercent,
            Double answeredDeltaPercent,
            double focusHours,
            int studyStreakDays,
            int totalMistakeCount,
            int masteredMistakeCount,
            double mistakeMasteryPercent,
            int workgroupCount,
            int recentChatSessionCount
    ) {}

    public record ScoreTrendPointDto(
            String attemptId,
            String paperTitle,
            String dateLabel,
            double earnedScore,
            double maxScore,
            double accuracyPercent,
            int answeredCount
    ) {}

    public record QuestionTypeStatDto(
            String questionType,
            String label,
            int totalAnswered,
            double averageScoreRatePercent
    ) {}

    public record MistakeMasteryDistDto(
            int unmastered,
            int reviewing,
            int mastered
    ) {}

    public record WeakKnowledgeNodeDto(
            String kbId,
            String kbName,
            String nodeId,
            String nodeTitle,
            int mistakeCount,
            int totalWrongTimes
    ) {}

    public record RecentActivityDto(
            String kind,
            String title,
            String subtitle,
            String targetRoute,
            LocalDateTime occurredAt
    ) {}

    public record LearningDiagnosisResponse(
            KpiOverviewDto kpi,
            List<ScoreTrendPointDto> scoreTrend,
            List<QuestionTypeStatDto> questionTypeAccuracy,
            MistakeMasteryDistDto mistakeMastery,
            List<WeakKnowledgeNodeDto> weakNodes,
            List<RecentActivityDto> recentActivities
    ) {}
}
