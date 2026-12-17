package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("vocab_user_preference")
public class VocabUserPreference {

    @TableId(type = IdType.INPUT)
    private Long userId;
    private Long activeBookId;
    private Integer dailyNewLimit;
    private Integer dailyReviewLimit;
    private String voiceAccent;
    private BigDecimal speechRate;
    private String schedulerAlgo;
    private LocalDateTime updatedAt;

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Long getActiveBookId() { return activeBookId; }
    public void setActiveBookId(Long activeBookId) { this.activeBookId = activeBookId; }

    public Integer getDailyNewLimit() { return dailyNewLimit; }
    public void setDailyNewLimit(Integer dailyNewLimit) { this.dailyNewLimit = dailyNewLimit; }

    public Integer getDailyReviewLimit() { return dailyReviewLimit; }
    public void setDailyReviewLimit(Integer dailyReviewLimit) { this.dailyReviewLimit = dailyReviewLimit; }

    public String getVoiceAccent() { return voiceAccent; }
    public void setVoiceAccent(String voiceAccent) { this.voiceAccent = voiceAccent; }

    public BigDecimal getSpeechRate() { return speechRate; }
    public void setSpeechRate(BigDecimal speechRate) { this.speechRate = speechRate; }

    public String getSchedulerAlgo() { return schedulerAlgo; }
    public void setSchedulerAlgo(String schedulerAlgo) { this.schedulerAlgo = schedulerAlgo; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
