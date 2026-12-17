package com.smlos.core.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 英语学习中心 DTO（TASK-025 / REQ-011 / ADR-018）。
 */
public final class VocabDtos {

    private VocabDtos() {
    }

    public record VocabPreferenceDto(
            String activeBookId,
            int dailyNewLimit,
            int dailyReviewLimit,
            String voiceAccent,
            double speechRate,
            String schedulerAlgo
    ) {}

    public record UpdatePreferenceRequest(
            String activeBookId,
            @Min(5) @Max(100) Integer dailyNewLimit,
            @Min(10) @Max(300) Integer dailyReviewLimit,
            String voiceAccent,
            @DecimalMin("0.60") @DecimalMax("1.40") Double speechRate,
            String schedulerAlgo
    ) {}

    public record VocabBookDto(
            String id,
            String scope,
            String code,
            String name,
            String description,
            String sourceType,
            String sourceKbId,
            String coverColor,
            int wordCount,
            int masteredCount,
            int learningCount,
            int reviewCount,
            int dueCount,
            int newCount,
            double progressPercent,
            boolean canEdit,
            boolean canDelete,
            LocalDateTime createdAt
    ) {}

    public record OverviewStatsDto(
            int todayReviewedCount,
            int todayNewLearnedCount,
            int dueReviewCount,
            int totalMasteredCount,
            int totalLearningCount,
            int totalReviewCount,
            int totalDictWords
    ) {}

    public record VocabOverviewResponse(
            VocabPreferenceDto preference,
            OverviewStatsDto stats,
            VocabBookDto activeBook,
            List<VocabBookDto> books
    ) {}

    public record VocabWordItemDto(
            String wordId,
            String word,
            String phonetic,
            String pos,
            String translation,
            String definition,
            List<String> tags,
            int collins,
            int oxford,
            String status,
            int stage,
            double easeFactor,
            int intervalMinutes,
            int repetitions,
            int lapses,
            LocalDateTime nextReviewAt,
            String sourceFilename,
            Integer sourcePageNo,
            String sourceSnippet
    ) {}

    public record BookWordsPageResponse(
            VocabBookDto book,
            int page,
            int pageSize,
            long total,
            List<VocabWordItemDto> items
    ) {}

    public record CreateWordBookRequest(
            @NotBlank(message = "单词本名称不能为空")
            @Size(max = 128, message = "单词本名称不能超过 128 字")
            String name,
            @Size(max = 500) String description,
            String coverColor,
            List<String> initialWords
    ) {}

    public record AddWordsToBookRequest(
            @NotNull(message = "请提供要添加的单词列表")
            List<String> words
    ) {}

    public record AddWordsResultResponse(
            int addedCount,
            int skippedExistingCount,
            List<String> unmatchedWords,
            int totalBookWords
    ) {}

    public record ExtractFromKbRequest(
            @NotBlank(message = "请选择来源课程知识库")
            String kbId,
            @Size(max = 128) String bookName,
            @Size(max = 500) String description,
            Boolean excludeBasicZk,
            Boolean excludeMastered,
            List<String> filterTags,
            @Min(10) @Max(300) Integer maxWords,
            Boolean previewOnly,
            List<String> selectedWordIds
    ) {}

    public record ExtractedWordCandidateDto(
            String wordId,
            String word,
            String phonetic,
            String pos,
            String translation,
            List<String> tags,
            int frequency,
            String userStatus,
            String sourceFilename,
            Integer sourcePageNo,
            String sourceSnippet
    ) {}

    public record ExtractFromKbResponse(
            boolean previewOnly,
            String kbId,
            String kbName,
            int scannedPassages,
            int matchedCount,
            VocabBookDto createdBook,
            List<ExtractedWordCandidateDto> candidates
    ) {}

    public record MeaningOptionDto(
            String wordId,
            String label
    ) {}

    public record StudyQueueItemDto(
            String wordId,
            String word,
            String phonetic,
            String pos,
            String translation,
            String definition,
            List<String> tags,
            String queueKind, // DUE_REVIEW | NEW_WORD
            String status,
            int stage,
            double easeFactor,
            int repetitions,
            int lapses,
            String sourceFilename,
            Integer sourcePageNo,
            String sourceSnippet,
            List<MeaningOptionDto> meaningOptions,
            java.util.Map<String, String> previewIntervals
    ) {}

    public record StudyQueueResponse(
            VocabBookDto book,
            String mode,
            String schedulerAlgo,
            int todayReviewedCount,
            int todayNewLearnedCount,
            int dailyNewLimit,
            int dueTotal,
            int newIncluded,
            List<StudyQueueItemDto> items
    ) {}

    public record SubmitReviewRequest(
            @NotBlank(message = "缺少单词 ID") String wordId,
            String bookId,
            @NotBlank(message = "缺少训练模式") String mode, // CARD | DICTATION | LISTENING
            @NotBlank(message = "缺少记忆判定") String outcome, // KNOW | FUZZY | FORGOT
            String typedAnswer,
            Integer responseMs
    ) {}

    public record SubmitReviewResponse(
            String wordId,
            String word,
            String outcome,
            String nextStatus,
            int nextStage,
            double nextEaseFactor,
            int nextIntervalMinutes,
            String intervalLabel,
            LocalDateTime nextReviewAt,
            boolean requeueInSession,
            int lapses,
            int correctStreak
    ) {}

    // ---------- TASK-026：学习数据看板与 AI 主动助学 DTO ----------

    public record HeatmapDayDto(
            String date,
            int weekday,
            String weekdayLabel,
            int count,
            int level
    ) {}

    public record RetentionPointDto(
            int stage,
            String label,
            int sampleCount,
            Double actualRate,
            double displayRate,
            double theoreticalRate
    ) {}

    public record MasteryDistributionDto(
            int newCount,
            int learningCount,
            int reviewCount,
            int masteredCount
    ) {}

    public record VocabAnalyticsResponse(
            int streakDays,
            int todayReviewedCount,
            int todayNewLearnedCount,
            int dailyNewLimit,
            int dueReviewCount,
            int totalMasteredCount,
            String schedulerAlgo,
            MasteryDistributionDto activeBookDistribution,
            MasteryDistributionDto globalDistribution,
            List<HeatmapDayDto> heatmapDays,
            List<RetentionPointDto> retentionCurve
    ) {}

    public record WordAiAssistRequest(
            String contentType, // MNEMONIC | EXAMPLES
            String providerId,
            Boolean forceRefresh
    ) {}

    public record WordAiAssistResponse(
            String wordId,
            String word,
            String contentType,
            boolean cached,
            String modelName,
            Object payload
    ) {}

    public record MicroStoryRequest(
            List<String> wordIds,
            String providerId
    ) {}

    public record StoryTargetWordDto(
            String wordId,
            String word,
            String phonetic,
            String translation
    ) {}

    public record MicroStoryResponse(
            String titleEn,
            String titleZh,
            String storyEn,
            String storyZh,
            String modelName,
            List<StoryTargetWordDto> targetWords
    ) {}

    public record KbSentenceRequest(
            @NotBlank(message = "缺少单词 ID") String wordId,
            @NotBlank(message = "请选择关联课程知识库") String kbId,
            String providerId
    ) {}

    public record KbSentenceItemDto(
            String en,
            String zh,
            String contextNote
    ) {}

    public record KbSentenceSourceDto(
            String filename,
            Integer pageNo,
            String snippet
    ) {}

    public record KbSentenceResponse(
            String wordId,
            String word,
            String kbId,
            String kbName,
            String modelName,
            List<KbSentenceItemDto> sentences,
            List<KbSentenceSourceDto> sources
    ) {}
}
