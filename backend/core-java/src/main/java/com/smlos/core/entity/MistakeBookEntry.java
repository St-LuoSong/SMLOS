package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("mistake_book_entry")
public class MistakeBookEntry {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private Long kbId;
    private Long paperId;
    private Long attemptId;
    private Long questionId;
    private Long bankQuestionId;
    private String questionFingerprint;
    private String questionType;
    private String difficulty;
    private String masteryStatus;
    private Integer wrongCount;
    private Integer practiceCount;
    private BigDecimal lastScore;
    private BigDecimal maxScore;
    private String lastUserAnswerJson;
    private String lastGradingDetailJson;
    private String questionSnapshotJson;
    private String knowledgeNodeIdsJson;
    private String userNote;
    private LocalDateTime lastWrongAt;
    private LocalDateTime lastPracticedAt;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getKbId() { return kbId; }
    public void setKbId(Long kbId) { this.kbId = kbId; }
    public Long getPaperId() { return paperId; }
    public void setPaperId(Long paperId) { this.paperId = paperId; }
    public Long getAttemptId() { return attemptId; }
    public void setAttemptId(Long attemptId) { this.attemptId = attemptId; }
    public Long getQuestionId() { return questionId; }
    public void setQuestionId(Long questionId) { this.questionId = questionId; }
    public Long getBankQuestionId() { return bankQuestionId; }
    public void setBankQuestionId(Long bankQuestionId) { this.bankQuestionId = bankQuestionId; }
    public String getQuestionFingerprint() { return questionFingerprint; }
    public void setQuestionFingerprint(String questionFingerprint) { this.questionFingerprint = questionFingerprint; }
    public String getQuestionType() { return questionType; }
    public void setQuestionType(String questionType) { this.questionType = questionType; }
    public String getDifficulty() { return difficulty; }
    public void setDifficulty(String difficulty) { this.difficulty = difficulty; }
    public String getMasteryStatus() { return masteryStatus; }
    public void setMasteryStatus(String masteryStatus) { this.masteryStatus = masteryStatus; }
    public Integer getWrongCount() { return wrongCount; }
    public void setWrongCount(Integer wrongCount) { this.wrongCount = wrongCount; }
    public Integer getPracticeCount() { return practiceCount; }
    public void setPracticeCount(Integer practiceCount) { this.practiceCount = practiceCount; }
    public BigDecimal getLastScore() { return lastScore; }
    public void setLastScore(BigDecimal lastScore) { this.lastScore = lastScore; }
    public BigDecimal getMaxScore() { return maxScore; }
    public void setMaxScore(BigDecimal maxScore) { this.maxScore = maxScore; }
    public String getLastUserAnswerJson() { return lastUserAnswerJson; }
    public void setLastUserAnswerJson(String lastUserAnswerJson) { this.lastUserAnswerJson = lastUserAnswerJson; }
    public String getLastGradingDetailJson() { return lastGradingDetailJson; }
    public void setLastGradingDetailJson(String lastGradingDetailJson) { this.lastGradingDetailJson = lastGradingDetailJson; }
    public String getQuestionSnapshotJson() { return questionSnapshotJson; }
    public void setQuestionSnapshotJson(String questionSnapshotJson) { this.questionSnapshotJson = questionSnapshotJson; }
    public String getKnowledgeNodeIdsJson() { return knowledgeNodeIdsJson; }
    public void setKnowledgeNodeIdsJson(String knowledgeNodeIdsJson) { this.knowledgeNodeIdsJson = knowledgeNodeIdsJson; }
    public String getUserNote() { return userNote; }
    public void setUserNote(String userNote) { this.userNote = userNote; }
    public LocalDateTime getLastWrongAt() { return lastWrongAt; }
    public void setLastWrongAt(LocalDateTime lastWrongAt) { this.lastWrongAt = lastWrongAt; }
    public LocalDateTime getLastPracticedAt() { return lastPracticedAt; }
    public void setLastPracticedAt(LocalDateTime lastPracticedAt) { this.lastPracticedAt = lastPracticedAt; }
    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
