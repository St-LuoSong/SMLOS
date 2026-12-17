package com.smlos.core.service.vocab;

import com.smlos.core.entity.VocabUserProgress;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 二期 SM-2 动态遗忘曲线调度策略（TASK-026 / REQ-011 / ADR-018）：
 * - 前 3 级保留学习步长（5m → 30m → 12h）；
 * - 毕业后按标准 SM-2 算法根据 ease_factor 与上一次 interval_minutes 动态放大复习间隔；
 * - 存量 FIXED_LADDER 进度切换至 SM2 零数据丢失、无需改表。
 */
@Component
public class Sm2DynamicStrategy implements VocabScheduleStrategy {

    public static final String ALGO_CODE = "SM2";

    private static final int[] LEARNING_STEPS_MINUTES = {5, 30, 720};
    private static final int ONE_DAY_MINUTES = 1440;
    private static final int SIX_DAYS_MINUTES = 8640;
    private static final int MAX_INTERVAL_MINUTES = 180 * ONE_DAY_MINUTES; // 180 天上限
    private static final BigDecimal MIN_EASE = new BigDecimal("1.30");
    private static final BigDecimal MAX_EASE = new BigDecimal("3.00");
    private static final BigDecimal DEFAULT_EASE = new BigDecimal("2.50");

    @Override
    public String algorithmCode() {
        return ALGO_CODE;
    }

    @Override
    public ScheduleResult schedule(VocabUserProgress current, String outcome, LocalDateTime now) {
        String normOutcome = outcome != null ? outcome.trim().toUpperCase(Locale.ROOT) : "FORGOT";
        boolean isNew = current == null
                || current.getStatus() == null
                || "NEW".equalsIgnoreCase(current.getStatus())
                || (current.getRepetitions() != null && current.getRepetitions() == 0 && current.getLastReviewedAt() == null);

        int curStage = current != null && current.getStage() != null ? Math.max(0, current.getStage()) : 0;
        BigDecimal curEase = current != null && current.getEaseFactor() != null ? current.getEaseFactor() : DEFAULT_EASE;
        int curInterval = current != null && current.getIntervalMinutes() != null ? Math.max(0, current.getIntervalMinutes()) : 0;
        int curReps = current != null && current.getRepetitions() != null ? current.getRepetitions() : 0;
        int curLapses = current != null && current.getLapses() != null ? current.getLapses() : 0;
        int curStreak = current != null && current.getCorrectStreak() != null ? current.getCorrectStreak() : 0;

        int quality = switch (normOutcome) {
            case "KNOW" -> 5;
            case "FUZZY" -> 3;
            default -> 1;
        };

        // SM-2 标准难易系数公式：EF' = EF + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))
        double delta = 0.1 - (5 - quality) * (0.08 + (5 - quality) * 0.02);
        BigDecimal nextEase = clampEase(curEase.add(BigDecimal.valueOf(delta)));

        int nextStage;
        int nextInterval;
        int nextReps;
        int nextLapses = curLapses;
        int nextStreak;
        boolean requeue;
        String nextStatus;

        if ("FORGOT".equals(normOutcome)) {
            nextStage = 0;
            nextInterval = LEARNING_STEPS_MINUTES[0]; // 5 分钟
            nextReps = 0;
            nextLapses = curLapses + 1;
            nextStreak = 0;
            requeue = true;
            nextStatus = "LEARNING";
        } else if ("FUZZY".equals(normOutcome)) {
            nextStreak = 0;
            nextReps = curReps;
            requeue = true;
            if (curStage < 3) {
                nextStage = Math.max(0, curStage - 1);
                nextInterval = LEARNING_STEPS_MINUTES[nextStage];
                nextStatus = "LEARNING";
            } else {
                // 已毕业词模糊：适度缩短至上次间隔的 70%（不低于 12 小时）并轮内巩固
                nextStage = Math.max(3, curStage - 1);
                nextInterval = Math.max(720, (int) Math.round(Math.max(ONE_DAY_MINUTES, curInterval) * 0.7));
                nextStatus = "LEARNING";
            }
        } else {
            // KNOW
            nextReps = curReps + 1;
            nextStreak = curStreak + 1;
            requeue = false;
            if (isNew) {
                nextStage = 1;
                nextInterval = LEARNING_STEPS_MINUTES[1]; // 30 分钟
                nextStatus = "LEARNING";
            } else if (curStage < 2) {
                nextStage = curStage + 1;
                nextInterval = LEARNING_STEPS_MINUTES[nextStage]; // 12 小时
                nextStatus = "LEARNING";
            } else if (curStage == 2) {
                // 从学习步毕业 -> 1 天
                nextStage = 3;
                nextInterval = ONE_DAY_MINUTES;
                nextStatus = "REVIEW";
            } else {
                // SM-2 毕业期动态倍增
                nextStage = Math.min(7, curStage + 1);
                int baseInterval = curInterval >= ONE_DAY_MINUTES ? curInterval : ONE_DAY_MINUTES;
                if (curStage == 3 && baseInterval <= ONE_DAY_MINUTES) {
                    nextInterval = SIX_DAYS_MINUTES; // SM-2 第二次毕业间隔 6 天
                } else {
                    nextInterval = Math.min(
                            MAX_INTERVAL_MINUTES,
                            Math.max(ONE_DAY_MINUTES, (int) Math.round(baseInterval * nextEase.doubleValue()))
                    );
                }
                nextStatus = nextInterval >= 7 * ONE_DAY_MINUTES ? "MASTERED" : "REVIEW";
            }
        }

        LocalDateTime nextReviewAt = now.plusMinutes(nextInterval);
        return new ScheduleResult(
                nextStatus,
                nextStage,
                nextEase,
                nextInterval,
                nextReps,
                nextLapses,
                nextStreak,
                nextReviewAt,
                requeue,
                formatIntervalLabel(nextInterval)
        );
    }

    public static String formatIntervalLabel(int minutes) {
        if (minutes < 60) {
            return minutes + " 分钟后";
        }
        if (minutes < ONE_DAY_MINUTES) {
            int hours = Math.max(1, Math.round(minutes / 60.0f));
            return hours + " 小时后";
        }
        int days = Math.max(1, Math.round(minutes / (float) ONE_DAY_MINUTES));
        if (days >= 30) {
            int months = Math.round(days / 30.0f);
            return months + " 个月后";
        }
        return days + " 天后";
    }

    private BigDecimal clampEase(BigDecimal val) {
        BigDecimal scaled = val.setScale(2, RoundingMode.HALF_UP);
        if (scaled.compareTo(MIN_EASE) < 0) return MIN_EASE;
        if (scaled.compareTo(MAX_EASE) > 0) return MAX_EASE;
        return scaled;
    }
}
