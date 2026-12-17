package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("vocab_review_log")
public class VocabReviewLog {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long wordId;
    private Long bookId;
    private String mode;
    private String outcome;
    private String typedAnswer;
    private Integer responseMs;
    private String schedulerAlgo;
    private Integer prevStage;
    private Integer nextStage;
    private LocalDateTime reviewedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Long getWordId() { return wordId; }
    public void setWordId(Long wordId) { this.wordId = wordId; }

    public Long getBookId() { return bookId; }
    public void setBookId(Long bookId) { this.bookId = bookId; }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }

    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }

    public String getTypedAnswer() { return typedAnswer; }
    public void setTypedAnswer(String typedAnswer) { this.typedAnswer = typedAnswer; }

    public Integer getResponseMs() { return responseMs; }
    public void setResponseMs(Integer responseMs) { this.responseMs = responseMs; }

    public String getSchedulerAlgo() { return schedulerAlgo; }
    public void setSchedulerAlgo(String schedulerAlgo) { this.schedulerAlgo = schedulerAlgo; }

    public Integer getPrevStage() { return prevStage; }
    public void setPrevStage(Integer prevStage) { this.prevStage = prevStage; }

    public Integer getNextStage() { return nextStage; }
    public void setNextStage(Integer nextStage) { this.nextStage = nextStage; }

    public LocalDateTime getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(LocalDateTime reviewedAt) { this.reviewedAt = reviewedAt; }
}
