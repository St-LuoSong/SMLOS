package com.smlos.core.service.vocab;

import com.smlos.core.entity.VocabUserProgress;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 英语单词遗忘曲线调度策略接口（TASK-025 / REQ-011 / ADR-018）。
 * 首期采用固定艾宾浩斯阶梯（FIXED_LADDER）；二期（TASK-026）无缝扩展 SM-2 动态算法且无需改表。
 */
public interface VocabScheduleStrategy {

    String algorithmCode();

    ScheduleResult schedule(VocabUserProgress current, String outcome, LocalDateTime now);

    record ScheduleResult(
            String nextStatus,
            int nextStage,
            BigDecimal nextEaseFactor,
            int nextIntervalMinutes,
            int nextRepetitions,
            int nextLapses,
            int nextCorrectStreak,
            LocalDateTime nextReviewAt,
            boolean requeueInSession,
            String intervalLabel
    ) {}
}
