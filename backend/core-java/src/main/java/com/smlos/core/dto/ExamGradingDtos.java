package com.smlos.core.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 客观题自动判分、主观题 AI 按评分点批改与人工复核调分 DTO（TASK-012 / REQ-004 2.9）。
 */
public final class ExamGradingDtos {

    private ExamGradingDtos() {
    }

    public record GradeAttemptRequest(
            String providerId,
            String reasoningEffort,
            Boolean enableFillBlankAiReview
    ) {}

    public record RubricGradeItemDto(
            String point,
            double maxScore,
            double earnedScore,
            String status,
            String comment
    ) {}

    public record GradingDetailDto(
            String graderMode,
            double confidence,
            List<RubricGradeItemDto> rubricResults,
            List<String> hitPoints,
            List<String> missingPoints,
            String deductionReason,
            String overallFeedback,
            String handwritingTranscript
    ) {}

    public record ManualAdjustLogDto(
            String operatorId,
            String operatorName,
            double beforeScore,
            double afterScore,
            String reason,
            LocalDateTime adjustedAt
    ) {}

    public record AdjustScoreRequest(
            @NotNull(message = "请填写调整后的最终得分")
            Double finalScore,
            @Size(max = 500, message = "调分原因不能超过 500 字")
            String reason,
            Boolean markReviewed
    ) {}

    public record ReportQuestionDto(
            String questionId,
            int orderNo,
            String questionType,
            String difficulty,
            double maxScore,
            String stem,
            List<ExamDtos.QuestionOptionDto> options,
            Object userAnswer,
            boolean answered,
            boolean flagged,
            boolean hasHandwritingImage,
            String handwritingImageName,
            Object standardAnswer,
            String analysis,
            List<ExamDtos.RubricPointDto> scoringRubric,
            List<ExamDtos.QuestionSourceAnchorDto> sourceAnchors,
            Double autoScore,
            Double aiScore,
            Double finalScore,
            Integer isCorrect,
            boolean needsManualReview,
            GradingDetailDto gradingDetail,
            List<ManualAdjustLogDto> manualAdjustLogs
    ) {}

    public record AttemptGradingReportResponse(
            String attemptId,
            String paperId,
            String kbId,
            String paperTitle,
            String examScope,
            String answerReleasePolicy,
            String multiChoicePolicy,
            String status,
            String gradingStatus,
            LocalDateTime startedAt,
            LocalDateTime submittedAt,
            boolean autoSubmitted,
            int durationMinutes,
            int questionCount,
            int answeredCount,
            int correctCount,
            int partialCount,
            int wrongCount,
            int needsReviewCount,
            double maxScore,
            double objectiveMaxScore,
            double subjectiveMaxScore,
            double objectiveScore,
            double subjectiveScore,
            double totalScore,
            double accuracyPercent,
            boolean canManualAdjust,
            List<ReportQuestionDto> questions
    ) {}
}
