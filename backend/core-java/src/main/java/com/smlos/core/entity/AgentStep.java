package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("agent_step")
public class AgentStep {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long runId;
    private Integer stepNo;
    private String stepType;
    private String toolName;
    private String toolTier;
    private String toolTarget;
    private String toolCallId;
    private String title;
    private String thoughtSummary;
    private String inputJson;
    private String outputSummary;
    private String artifactRefJson;
    private String status;
    private String errorMessage;
    private Long latencyMs;
    private Integer promptTokens;
    private Integer completionTokens;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getRunId() { return runId; }
    public void setRunId(Long runId) { this.runId = runId; }
    public Integer getStepNo() { return stepNo; }
    public void setStepNo(Integer stepNo) { this.stepNo = stepNo; }
    public String getStepType() { return stepType; }
    public void setStepType(String stepType) { this.stepType = stepType; }
    public String getToolName() { return toolName; }
    public void setToolName(String toolName) { this.toolName = toolName; }
    public String getToolTier() { return toolTier; }
    public void setToolTier(String toolTier) { this.toolTier = toolTier; }
    public String getToolTarget() { return toolTarget; }
    public void setToolTarget(String toolTarget) { this.toolTarget = toolTarget; }
    public String getToolCallId() { return toolCallId; }
    public void setToolCallId(String toolCallId) { this.toolCallId = toolCallId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getThoughtSummary() { return thoughtSummary; }
    public void setThoughtSummary(String thoughtSummary) { this.thoughtSummary = thoughtSummary; }
    public String getInputJson() { return inputJson; }
    public void setInputJson(String inputJson) { this.inputJson = inputJson; }
    public String getOutputSummary() { return outputSummary; }
    public void setOutputSummary(String outputSummary) { this.outputSummary = outputSummary; }
    public String getArtifactRefJson() { return artifactRefJson; }
    public void setArtifactRefJson(String artifactRefJson) { this.artifactRefJson = artifactRefJson; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public Long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(Long latencyMs) { this.latencyMs = latencyMs; }
    public Integer getPromptTokens() { return promptTokens; }
    public void setPromptTokens(Integer promptTokens) { this.promptTokens = promptTokens; }
    public Integer getCompletionTokens() { return completionTokens; }
    public void setCompletionTokens(Integer completionTokens) { this.completionTokens = completionTokens; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
