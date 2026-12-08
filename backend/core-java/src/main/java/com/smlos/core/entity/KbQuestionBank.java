package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("kb_question_bank")
public class KbQuestionBank {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long kbId;
    private Long ownerUserId;
    private String questionType;
    private String difficulty;
    private String stem;
    private String optionsJson;
    private String standardAnswerJson;
    private String analysis;
    private String scoringRubricJson;
    private BigDecimal defaultScore;
    private String knowledgeNodeIdsJson;
    private String sourceAnchorsJson;
    private String qualityStatus;
    private String consistencyWarningsJson;
    private Integer usageCount;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getKbId() { return kbId; }
    public void setKbId(Long kbId) { this.kbId = kbId; }
    public Long getOwnerUserId() { return ownerUserId; }
    public void setOwnerUserId(Long ownerUserId) { this.ownerUserId = ownerUserId; }
    public String getQuestionType() { return questionType; }
    public void setQuestionType(String questionType) { this.questionType = questionType; }
    public String getDifficulty() { return difficulty; }
    public void setDifficulty(String difficulty) { this.difficulty = difficulty; }
    public String getStem() { return stem; }
    public void setStem(String stem) { this.stem = stem; }
    public String getOptionsJson() { return optionsJson; }
    public void setOptionsJson(String optionsJson) { this.optionsJson = optionsJson; }
    public String getStandardAnswerJson() { return standardAnswerJson; }
    public void setStandardAnswerJson(String standardAnswerJson) { this.standardAnswerJson = standardAnswerJson; }
    public String getAnalysis() { return analysis; }
    public void setAnalysis(String analysis) { this.analysis = analysis; }
    public String getScoringRubricJson() { return scoringRubricJson; }
    public void setScoringRubricJson(String scoringRubricJson) { this.scoringRubricJson = scoringRubricJson; }
    public BigDecimal getDefaultScore() { return defaultScore; }
    public void setDefaultScore(BigDecimal defaultScore) { this.defaultScore = defaultScore; }
    public String getKnowledgeNodeIdsJson() { return knowledgeNodeIdsJson; }
    public void setKnowledgeNodeIdsJson(String knowledgeNodeIdsJson) { this.knowledgeNodeIdsJson = knowledgeNodeIdsJson; }
    public String getSourceAnchorsJson() { return sourceAnchorsJson; }
    public void setSourceAnchorsJson(String sourceAnchorsJson) { this.sourceAnchorsJson = sourceAnchorsJson; }
    public String getQualityStatus() { return qualityStatus; }
    public void setQualityStatus(String qualityStatus) { this.qualityStatus = qualityStatus; }
    public String getConsistencyWarningsJson() { return consistencyWarningsJson; }
    public void setConsistencyWarningsJson(String consistencyWarningsJson) { this.consistencyWarningsJson = consistencyWarningsJson; }
    public Integer getUsageCount() { return usageCount; }
    public void setUsageCount(Integer usageCount) { this.usageCount = usageCount; }
    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
