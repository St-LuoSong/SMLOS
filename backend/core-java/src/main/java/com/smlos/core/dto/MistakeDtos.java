package com.smlos.core.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 错题本、薄弱点统计、专项练习组卷与试题一键 AI 诊断 DTO（TASK-013 / REQ-004 2.9 / REQ-005）。
 */
public final class MistakeDtos {

    private MistakeDtos() {
    }

    public record NodeTagDto(
            String nodeId,
            String title
    ) {}

    public record MistakeEntryResponse(
            String id,
            String kbId,
            String kbName,
            String paperId,
            String attemptId,
            String questionId,
            String questionType,
            String difficulty,
            String masteryStatus,
            int wrongCount,
            int practiceCount,
            double lastScore,
            double maxScore,
            String stem,
            List<ExamDtos.QuestionOptionDto> options,
            int blankCount,
            Object lastUserAnswer,
            Object standardAnswer,
            String analysis,
            List<ExamDtos.RubricPointDto> scoringRubric,
            List<ExamDtos.QuestionSourceAnchorDto> sourceAnchors,
            List<NodeTagDto> knowledgeNodes,
            ExamGradingDtos.GradingDetailDto lastGradingDetail,
            String userNote,
            LocalDateTime lastWrongAt,
            LocalDateTime lastPracticedAt
    ) {}

    public record TypeStatDto(
            String questionType,
            int count,
            int unmasteredCount
    ) {}

    public record WeakNodeStatDto(
            String nodeId,
            String nodeTitle,
            String kbId,
            String kbName,
            int mistakeCount,
            int totalWrongTimes,
            double avgScoreRate
    ) {}

    public record KbStatDto(
            String kbId,
            String kbName,
            int mistakeCount,
            int unmasteredCount
    ) {}

    public record MistakeStatsResponse(
            int totalMistakes,
            int unmasteredCount,
            int reviewingCount,
            int masteredCount,
            double masteryPercent,
            List<TypeStatDto> byQuestionType,
            List<WeakNodeStatDto> weakKnowledgeNodes,
            List<KbStatDto> byKnowledgeBase
    ) {}

    public record UpdateMistakeRequest(
            String masteryStatus,
            @Size(max = 2000, message = "错题笔记不能超过 2000 字")
            String userNote
    ) {}

    public record PracticeMistakeRequest(
            Object userAnswer,
            Boolean selfMarkedCorrect
    ) {}

    public record PracticeMistakeResponse(
            String mistakeId,
            boolean objectiveGraded,
            int isCorrect,
            double earnedScore,
            double maxScore,
            String feedback,
            String masteryStatus,
            int practiceCount,
            Object standardAnswer,
            String analysis
    ) {}

    public record GeneratePracticePaperRequest(
            List<String> mistakeIds,
            String kbId,
            String kbNodeId,
            String masteryStatus,
            @Size(max = 200, message = "专项练习卷名称不能超过 200 字")
            String title,
            @Min(5) @Max(180)
            Integer durationMinutes,
            @Min(1) @Max(30)
            Integer maxQuestions
    ) {}

    public record GeneratePracticePaperResponse(
            String paperId,
            String attemptId,
            String paperTitle,
            int questionCount,
            double totalScore
    ) {}

    public record AiDiagnoseSessionResponse(
            String sessionId,
            String title,
            String kbId,
            String kbNodeId,
            String initialPrompt
    ) {}
}
