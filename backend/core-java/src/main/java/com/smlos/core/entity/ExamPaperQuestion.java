package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("exam_paper_question")
public class ExamPaperQuestion {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long paperId;
    private Long bankQuestionId;
    private Integer orderNo;
    private Integer sectionNo;
    private String questionType;
    private String difficulty;
    private BigDecimal score;
    private String stem;
    private String optionsJson;
    private String standardAnswerJson;
    private String analysis;
    private String scoringRubricJson;
    private String knowledgeNodeIdsJson;
    private String sourceAnchorsJson;
    private String sourceOrigin;
    private String consistencyStatus;
    private String consistencyNotes;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getPaperId() { return paperId; }
    public void setPaperId(Long paperId) { this.paperId = paperId; }
    public Long getBankQuestionId() { return bankQuestionId; }
    public void setBankQuestionId(Long bankQuestionId) { this.bankQuestionId = bankQuestionId; }
    public Integer getOrderNo() { return orderNo; }
    public void setOrderNo(Integer orderNo) { this.orderNo = orderNo; }
    public Integer getSectionNo() { return sectionNo; }
    public void setSectionNo(Integer sectionNo) { this.sectionNo = sectionNo; }
    public String getQuestionType() { return questionType; }
    public void setQuestionType(String questionType) { this.questionType = questionType; }
    public String getDifficulty() { return difficulty; }
    public void setDifficulty(String difficulty) { this.difficulty = difficulty; }
    public BigDecimal getScore() { return score; }
    public void setScore(BigDecimal score) { this.score = score; }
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
    public String getKnowledgeNodeIdsJson() { return knowledgeNodeIdsJson; }
    public void setKnowledgeNodeIdsJson(String knowledgeNodeIdsJson) { this.knowledgeNodeIdsJson = knowledgeNodeIdsJson; }
    public String getSourceAnchorsJson() { return sourceAnchorsJson; }
    public void setSourceAnchorsJson(String sourceAnchorsJson) { this.sourceAnchorsJson = sourceAnchorsJson; }
    public String getSourceOrigin() { return sourceOrigin; }
    public void setSourceOrigin(String sourceOrigin) { this.sourceOrigin = sourceOrigin; }
    public String getConsistencyStatus() { return consistencyStatus; }
    public void setConsistencyStatus(String consistencyStatus) { this.consistencyStatus = consistencyStatus; }
    public String getConsistencyNotes() { return consistencyNotes; }
    public void setConsistencyNotes(String consistencyNotes) { this.consistencyNotes = consistencyNotes; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
