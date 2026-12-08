package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("exam_attempt_answer")
public class ExamAttemptAnswer {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long attemptId;
    private Long questionId;
    private Integer orderNo;
    private String questionType;
    private BigDecimal maxScore;
    private String userAnswerJson;
    private Integer isAnswered;
    private Integer isFlagged;
    private String handwritingImageKey;
    private String handwritingImageName;
    private BigDecimal autoScore;
    private BigDecimal aiScore;
    private BigDecimal finalScore;
    private Integer isCorrect;
    private String gradingDetailJson;
    private Integer needsManualReview;
    private String manualAdjustLogJson;
    private LocalDateTime savedAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAttemptId() { return attemptId; }
    public void setAttemptId(Long attemptId) { this.attemptId = attemptId; }
    public Long getQuestionId() { return questionId; }
    public void setQuestionId(Long questionId) { this.questionId = questionId; }
    public Integer getOrderNo() { return orderNo; }
    public void setOrderNo(Integer orderNo) { this.orderNo = orderNo; }
    public String getQuestionType() { return questionType; }
    public void setQuestionType(String questionType) { this.questionType = questionType; }
    public BigDecimal getMaxScore() { return maxScore; }
    public void setMaxScore(BigDecimal maxScore) { this.maxScore = maxScore; }
    public String getUserAnswerJson() { return userAnswerJson; }
    public void setUserAnswerJson(String userAnswerJson) { this.userAnswerJson = userAnswerJson; }
    public Integer getIsAnswered() { return isAnswered; }
    public void setIsAnswered(Integer isAnswered) { this.isAnswered = isAnswered; }
    public Integer getIsFlagged() { return isFlagged; }
    public void setIsFlagged(Integer isFlagged) { this.isFlagged = isFlagged; }
    public String getHandwritingImageKey() { return handwritingImageKey; }
    public void setHandwritingImageKey(String handwritingImageKey) { this.handwritingImageKey = handwritingImageKey; }
    public String getHandwritingImageName() { return handwritingImageName; }
    public void setHandwritingImageName(String handwritingImageName) { this.handwritingImageName = handwritingImageName; }
    public BigDecimal getAutoScore() { return autoScore; }
    public void setAutoScore(BigDecimal autoScore) { this.autoScore = autoScore; }
    public BigDecimal getAiScore() { return aiScore; }
    public void setAiScore(BigDecimal aiScore) { this.aiScore = aiScore; }
    public BigDecimal getFinalScore() { return finalScore; }
    public void setFinalScore(BigDecimal finalScore) { this.finalScore = finalScore; }
    public Integer getIsCorrect() { return isCorrect; }
    public void setIsCorrect(Integer isCorrect) { this.isCorrect = isCorrect; }
    public String getGradingDetailJson() { return gradingDetailJson; }
    public void setGradingDetailJson(String gradingDetailJson) { this.gradingDetailJson = gradingDetailJson; }
    public Integer getNeedsManualReview() { return needsManualReview; }
    public void setNeedsManualReview(Integer needsManualReview) { this.needsManualReview = needsManualReview; }
    public String getManualAdjustLogJson() { return manualAdjustLogJson; }
    public void setManualAdjustLogJson(String manualAdjustLogJson) { this.manualAdjustLogJson = manualAdjustLogJson; }
    public LocalDateTime getSavedAt() { return savedAt; }
    public void setSavedAt(LocalDateTime savedAt) { this.savedAt = savedAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
