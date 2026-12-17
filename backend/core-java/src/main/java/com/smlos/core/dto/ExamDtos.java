package com.smlos.core.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class ExamDtos {

    private ExamDtos() {
    }

    public record QuestionOptionDto(
            @NotBlank String key,
            @NotBlank String text
    ) {}

    public record RubricPointDto(
            @NotBlank String point,
            @NotNull Double score,
            List<String> keywords
    ) {}

    public record QuestionSourceAnchorDto(
            String fileId,
            String filename,
            Integer pageNo,
            String locationLabel,
            String sectionTitle,
            String snippet
    ) {}

    public record PaperSectionDto(
            int sectionNo,
            String title,
            String description,
            String questionType,
            double totalScore,
            int questionCount
    ) {}

    public record QuestionTypeSpecRequest(
            @NotBlank String questionType,
            @NotBlank String difficulty,
            @NotNull @Min(1) @Max(50) Integer count,
            @NotNull Double score,
            Integer sectionNo,
            @Size(max = 120) String sectionTitle,
            @Size(max = 400) String sectionDescription
    ) {
        public QuestionTypeSpecRequest(String questionType, String difficulty, Integer count, Double score) {
            this(questionType, difficulty, count, score, null, null, null);
        }
    }

    public record GenerateExamRequest(
            String kbId,
            List<String> kbIds,
            String templateId,
            @Size(max = 200, message = "试卷名称不能超过 200 字")
            String title,
            @Size(max = 1000, message = "试卷说明不能超过 1000 字")
            String description,
            List<String> kbNodeIds,
            String generationMode,
            String multiChoicePolicy,
            @NotEmpty(message = "请至少配置一种题型规格")
            @Valid List<QuestionTypeSpecRequest> specs,
            List<PaperSectionDto> sections,
            Integer bankReuseRatio,
            String providerId,
            String reasoningEffort,
            @Size(max = 500, message = "额外出题要求不能超过 500 字")
            String customInstruction,
            LocalDateTime openAt,
            LocalDateTime deadlineAt,
            @Min(5) @Max(360)
            Integer durationMinutes
    ) {
        public GenerateExamRequest(
                String kbId,
                String title,
                String description,
                List<String> kbNodeIds,
                String generationMode,
                String multiChoicePolicy,
                List<QuestionTypeSpecRequest> specs,
                Integer bankReuseRatio,
                String providerId,
                String reasoningEffort,
                String customInstruction,
                LocalDateTime openAt,
                LocalDateTime deadlineAt,
                Integer durationMinutes
        ) {
            this(kbId, null, null, title, description, kbNodeIds, generationMode, multiChoicePolicy,
                    specs, null, bankReuseRatio, providerId, reasoningEffort, customInstruction, openAt, deadlineAt, durationMinutes);
        }
    }

    public record ExportExamPaperRequest(
            String format,
            String variant,
            Boolean includeAnswerSpace
    ) {}

    public record UpdatePaperMetaRequest(
            @Size(max = 200, message = "试卷名称不能超过 200 字")
            String title,
            @Size(max = 1000, message = "试卷说明不能超过 1000 字")
            String description,
            String multiChoicePolicy,
            LocalDateTime openAt,
            LocalDateTime deadlineAt,
            @Min(5) @Max(360)
            Integer durationMinutes
    ) {}

    public record UpdateQuestionRequest(
            @NotBlank(message = "题干不能为空")
            String stem,
            String difficulty,
            @NotNull Double score,
            List<QuestionOptionDto> options,
            @NotNull Object standardAnswer,
            String analysis,
            List<RubricPointDto> scoringRubric
    ) {}

    public record RegenerateQuestionRequest(
            String difficulty,
            Double score,
            String providerId,
            String reasoningEffort,
            @Size(max = 500, message = "重生成要求不能超过 500 字")
            String customInstruction
    ) {}

    public record PaperSummaryResponse(
            String id,
            String kbId,
            String kbName,
            List<String> kbIds,
            List<String> kbNames,
            String templateId,
            String title,
            String description,
            String status,
            String generationMode,
            String multiChoicePolicy,
            double totalScore,
            int questionCount,
            List<PaperSectionDto> sections,
            LocalDateTime openAt,
            LocalDateTime deadlineAt,
            int durationMinutes,
            String examScope,
            String answerReleasePolicy,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record PreviewQuestionResponse(
            String id,
            String paperId,
            String bankQuestionId,
            int orderNo,
            int sectionNo,
            String questionType,
            String difficulty,
            double score,
            String stem,
            List<QuestionOptionDto> options,
            Object standardAnswer,
            String analysis,
            List<RubricPointDto> scoringRubric,
            List<String> knowledgeNodeIds,
            List<QuestionSourceAnchorDto> sourceAnchors,
            String sourceOrigin,
            String consistencyStatus,
            String consistencyNotes
    ) {}

    public record PaperPreviewDetailResponse(
            PaperSummaryResponse paper,
            List<String> selectedNodeIds,
            List<PreviewQuestionResponse> questions
    ) {}

    public record PublishPaperResponse(
            PaperSummaryResponse paper,
            int newlyArchivedToBankCount,
            int totalBankLinkedCount
    ) {}

    public record BankQuestionResponse(
            String id,
            String kbId,
            String kbName,
            String questionType,
            String difficulty,
            double defaultScore,
            String stem,
            List<QuestionOptionDto> options,
            Object standardAnswer,
            String analysis,
            List<RubricPointDto> scoringRubric,
            List<String> knowledgeNodeIds,
            List<QuestionSourceAnchorDto> sourceAnchors,
            String qualityStatus,
            int usageCount,
            LocalDateTime createdAt
    ) {}
}
