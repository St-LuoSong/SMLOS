package com.smlos.core.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 在线答题工作台 DTO（TASK-011 / REQ-004 2.8）。
 * 红线约束：TakingQuestionDto 与 TakingAttemptResponse 在类型定义层面绝不包含
 * standardAnswer、analysis、scoringRubric、consistencyNotes、sourceAnchors 字段，
 * 确保考前与答题中严禁向前端泄露任何答案、解析或评分标准。
 */
public final class ExamAttemptDtos {

    private ExamAttemptDtos() {
    }

    /**
     * 仅存入 MySQL exam_attempt.paper_snapshot_json 的不可变完整快照（ADR-008），
     * 严禁直接返回给考前/作答中接口。
     */
    public record SnapshotQuestion(
            String questionId,
            String bankQuestionId,
            int orderNo,
            Integer sectionNo,
            String questionType,
            String difficulty,
            double score,
            String stem,
            List<ExamDtos.QuestionOptionDto> options,
            int blankCount,
            Object standardAnswer,
            String analysis,
            List<ExamDtos.RubricPointDto> scoringRubric,
            List<String> knowledgeNodeIds,
            List<ExamDtos.QuestionSourceAnchorDto> sourceAnchors
    ) {
        public SnapshotQuestion(
                String questionId,
                String bankQuestionId,
                int orderNo,
                String questionType,
                String difficulty,
                double score,
                String stem,
                List<ExamDtos.QuestionOptionDto> options,
                int blankCount,
                Object standardAnswer,
                String analysis,
                List<ExamDtos.RubricPointDto> scoringRubric,
                List<String> knowledgeNodeIds,
                List<ExamDtos.QuestionSourceAnchorDto> sourceAnchors
        ) {
            this(questionId, bankQuestionId, orderNo, 1, questionType, difficulty, score, stem, options,
                    blankCount, standardAnswer, analysis, scoringRubric, knowledgeNodeIds, sourceAnchors);
        }
    }

    public record PaperSnapshot(
            String paperId,
            String kbId,
            String title,
            String description,
            String generationMode,
            String multiChoicePolicy,
            int durationMinutes,
            double totalScore,
            int questionCount,
            String examScope,
            String answerReleasePolicy,
            LocalDateTime capturedAt,
            List<ExamDtos.PaperSectionDto> sections,
            List<SnapshotQuestion> questions
    ) {
        public PaperSnapshot(
                String paperId,
                String kbId,
                String title,
                String description,
                String generationMode,
                String multiChoicePolicy,
                int durationMinutes,
                double totalScore,
                int questionCount,
                String examScope,
                String answerReleasePolicy,
                LocalDateTime capturedAt,
                List<SnapshotQuestion> questions
        ) {
            this(paperId, kbId, title, description, generationMode, multiChoicePolicy, durationMinutes,
                    totalScore, questionCount, examScope, answerReleasePolicy, capturedAt, List.of(), questions);
        }
    }

    /**
     * 考前/作答中下发的单题安全视图：仅包含作答所需字段，严格剔除答案、解析与评分标准。
     */
    public record TakingQuestionDto(
            String questionId,
            int orderNo,
            int sectionNo,
            String questionType,
            String difficulty,
            double score,
            String stem,
            List<ExamDtos.QuestionOptionDto> options,
            int blankCount,
            Object userAnswer,
            boolean answered,
            boolean flagged,
            boolean hasHandwritingImage,
            String handwritingImageName
    ) {}

    /**
     * 在线答题工作台安全视图（支持断点恢复与服务端倒计时校准）。
     */
    public record TakingAttemptResponse(
            String attemptId,
            String paperId,
            String kbId,
            String paperTitle,
            String status,
            String multiChoicePolicy,
            int durationMinutes,
            LocalDateTime startedAt,
            LocalDateTime expiresAt,
            LocalDateTime serverNow,
            long remainingSeconds,
            LocalDateTime submittedAt,
            boolean autoSubmitted,
            int questionCount,
            int answeredCount,
            int flaggedCount,
            double maxScore,
            String gradingStatus,
            boolean resumed,
            List<ExamDtos.PaperSectionDto> sections,
            List<TakingQuestionDto> questions
    ) {}

    public record AttemptSummaryResponse(
            String attemptId,
            String paperId,
            String kbId,
            String paperTitle,
            String status,
            int durationMinutes,
            LocalDateTime startedAt,
            LocalDateTime expiresAt,
            long remainingSeconds,
            LocalDateTime submittedAt,
            boolean autoSubmitted,
            int questionCount,
            int answeredCount,
            double maxScore,
            Double totalScore,
            String gradingStatus
    ) {}

    public record AnswerSaveItem(
            @NotBlank(message = "questionId 不能为空")
            String questionId,
            Object userAnswer,
            Boolean flagged
    ) {}

    public record SaveAnswersRequest(
            @NotEmpty(message = "至少提交一道题的保存记录")
            @Valid List<AnswerSaveItem> items
    ) {}

    public record SaveAnswersResponse(
            String attemptId,
            String status,
            boolean autoSubmitted,
            LocalDateTime savedAt,
            long remainingSeconds,
            int answeredCount,
            int flaggedCount
    ) {}

    public record SubmitAttemptRequest(
            Boolean autoSubmitted
    ) {}

    public record SubmitAttemptResponse(
            String attemptId,
            String paperId,
            String paperTitle,
            String status,
            LocalDateTime submittedAt,
            boolean autoSubmitted,
            int questionCount,
            int answeredCount,
            double maxScore,
            String gradingStatus,
            String message
    ) {}

    public record HandwritingUploadResponse(
            String attemptId,
            String questionId,
            boolean hasHandwritingImage,
            String handwritingImageName,
            LocalDateTime savedAt
    ) {}
}
