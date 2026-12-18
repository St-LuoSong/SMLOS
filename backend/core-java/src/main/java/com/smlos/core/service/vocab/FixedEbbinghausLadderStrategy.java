package com.smlos.core.service.vocab;

import com.smlos.core.entity.VocabUserProgress;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 首期固定艾宾浩斯遗忘曲线阶梯调度器（TASK-025 / REQ-011）：
 * 8 档固定复习间隔：5分钟 → 30分钟 → 12小时 → 1天 → 2天 → 4天 → 7天 → 15天。
 * 同步维护 ease_factor 与 interval_minutes，为 TASK-026 SM-2 平滑切换保留完整记忆基线。
 */
@Component
public class FixedEbbinghausLadderStrategy implements VocabScheduleStrategy {

    public static final String ALGO_CODE = "FIXED_LADDER";

    public static final int[] LADDER_MINUTES = {
            5,        // stage 0: 5 分钟
            30,       // stage 1: 30 分钟
            720,      // stage 2: 12 小时
            1440,     // stage 3: 1 天
            2880,     // stage 4: 2 天
            5760,     // stage 5: 4 天
            10080,    // stage 6: 7 天（进入已掌握）
            21600     // stage 7: 15 天（长期稳固已掌握）
    };

    private static final String[] LADDER_LABELS = {
            "5 分钟后", "30 分钟后", "12 小时后", "1 天后", "2 天后", "4 天后", "7 天后", "15 天后"
    };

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

        int curStage = current != null && current.getStage() != null ? clampStage(current.getStage()) : 0;
        BigDecimal curEase = current != null && current.getEaseFactor() != null ? current.getEaseFactor() : DEFAULT_EASE;
        int curReps = current != null && current.getRepetitions() != null ? current.getRepetitions() : 0;
        int curLapses = current != null && current.getLapses() != null ? current.getLapses() : 0;
        int curStreak = current != null && current.getCorrectStreak() != null ? current.getCorrectStreak() : 0;

        int nextStage;
        BigDecimal nextEase;
        int nextReps;
        int nextLapses = curLapses;
        int nextStreak;
        boolean requeueInSession;

        switch (normOutcome) {
            case "KNOW" -> {
                // 新词首次认识直接跨入 stage 1（30分钟）；已有进度稳步升级至最高 15 天档
                nextStage = isNew ? 1 : Math.min(curStage + 1, LADDER_MINUTES.length - 1);
                nextEase = clampEase(curEase.add(new BigDecimal("0.05")));
                nextReps = curReps + 1;
                nextStreak = curStreak + 1;
                requeueInSession = false;
            }
            case "FUZZY" -> {
                // 模糊：回退一档（且最高回退至第 5 档“待巩固”，确保已掌握词标模糊后不再停留在 MASTERED）并安排轮内复现
                nextStage = Math.min(5, Math.max(0, curStage - 1));
                nextEase = clampEase(curEase.subtract(new BigDecimal("0.08")));
                nextReps = curReps;
                nextStreak = 0;
                requeueInSession = true;
            }
            default -> {
                // FORGOT（忘记 / 拼写错误）：重置回 0 档（5分钟），计入遗忘并在本轮延后数词后复现
                nextStage = 0;
                nextEase = clampEase(curEase.subtract(new BigDecimal("0.20")));
                nextReps = 0;
                nextLapses = curLapses + 1;
                nextStreak = 0;
                requeueInSession = true;
            }
        }

        int intervalMin = LADDER_MINUTES[nextStage];
        String nextStatus;
        if ("FORGOT".equals(normOutcome) || nextStage <= 2) {
            nextStatus = "LEARNING";
        } else if ("FUZZY".equals(normOutcome)) {
            nextStatus = "REVIEW";
        } else if (nextStage >= 6) {
            nextStatus = "MASTERED";
        } else {
            nextStatus = "REVIEW";
        }

        LocalDateTime nextReviewAt = now.plusMinutes(intervalMin);
        return new ScheduleResult(
                nextStatus,
                nextStage,
                nextEase,
                intervalMin,
                nextReps,
                nextLapses,
                nextStreak,
                nextReviewAt,
                requeueInSession,
                LADDER_LABELS[nextStage]
        );
    }

    private int clampStage(int stage) {
        return Math.max(0, Math.min(stage, LADDER_MINUTES.length - 1));
    }

    private BigDecimal clampEase(BigDecimal val) {
        BigDecimal scaled = val.setScale(2, RoundingMode.HALF_UP);
        if (scaled.compareTo(MIN_EASE) < 0) return MIN_EASE;
        if (scaled.compareTo(MAX_EASE) > 0) return MAX_EASE;
        return scaled;
    }
}
