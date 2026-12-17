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

/**
 * 试题模板库与样卷 AI 结构识别 DTO（TASK-024 / REQ-012 / ADR-019）。
 */
public final class ExamTemplateDtos {

    private ExamTemplateDtos() {
    }

    public record HeaderConfigDto(
            @Size(max = 120) String institution,
            @Size(max = 200) String subtitle,
            List<String> candidateFields,
            @Size(max = 400) String notice
    ) {}

    public record TemplateSectionDto(
            int sectionNo,
            @NotBlank(message = "大题标题不能为空") @Size(max = 120) String title,
            @NotBlank(message = "大题题型不能为空") String questionType,
            String difficulty,
            @NotNull @Min(1) @Max(50) Integer questionCount,
            @NotNull Double scorePerQuestion,
            Double sectionTotalScore,
            @Size(max = 300) String instruction,
            List<String> sampleQuestions
    ) {}

    public record FormattingConfigDto(
            Boolean includeAnswerSpace,
            Boolean includeAnalysisAppendix,
            String multiChoicePolicy,
            String paperStyle
    ) {}

    public record ScoreCheckDto(
            Double declaredTotalScore,
            double computedTotalScore,
            boolean matched,
            String warning
    ) {}

    public record TemplateScanResponse(
            String draftKey,
            String sourceFilename,
            String sourceFileExt,
            String recognizedBy,
            String name,
            String subjectTag,
            String examType,
            String description,
            int durationMinutes,
            double totalScore,
            HeaderConfigDto headerConfig,
            List<TemplateSectionDto> sections,
            FormattingConfigDto formatting,
            ScoreCheckDto scoreCheck,
            List<String> warnings
    ) {}

    public record SaveExamTemplateRequest(
            @NotBlank(message = "模板名称不能为空")
            @Size(max = 200, message = "模板名称不能超过 200 字")
            String name,
            @Size(max = 64) String subjectTag,
            @Size(max = 64) String examType,
            @Size(max = 500) String description,
            @Min(5) @Max(360) Integer durationMinutes,
            @Valid HeaderConfigDto headerConfig,
            @NotEmpty(message = "请至少保留一个大题分区")
            @Valid List<TemplateSectionDto> sections,
            @Valid FormattingConfigDto formatting,
            String draftKey,
            String sourceFilename,
            String sourceFileExt
    ) {}

    public record ExamTemplateResponse(
            String id,
            String scope,
            String ownerUserId,
            String name,
            String subjectTag,
            String examType,
            String description,
            int durationMinutes,
            double totalScore,
            int totalQuestionCount,
            HeaderConfigDto headerConfig,
            List<TemplateSectionDto> sections,
            FormattingConfigDto formatting,
            String sourceFilename,
            String sourceFileExt,
            boolean hasSourcePreview,
            int usageCount,
            boolean canEdit,
            boolean canDelete,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record GenerateFromTemplateRequest(
            @NotEmpty(message = "请至少选择一个目标课程知识库")
            List<String> kbIds,
            @Size(max = 200) String title,
            @Size(max = 1000) String description,
            List<String> kbNodeIds,
            /**
             * 难度偏好：TEMPLATE_DEFAULT | FOUNDATION（基础巩固）| STANDARD（期末标准）| CHALLENGE（拔高挑战）
             */
            String difficultyPreference,
            String generationMode,
            String multiChoicePolicy,
            Integer bankReuseRatio,
            String providerId,
            String reasoningEffort,
            @Size(max = 500) String customInstruction,
            Boolean includeSampleStyle,
            LocalDateTime openAt,
            LocalDateTime deadlineAt,
            @Min(5) @Max(360) Integer durationMinutes
    ) {}
}
