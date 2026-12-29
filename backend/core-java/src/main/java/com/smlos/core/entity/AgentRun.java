package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("agent_run")
public class AgentRun {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long userId;
    private Long kbId;
    private Long providerId;
    private String modelName;
    private String mode;
    private String title;
    private String goalText;
    private String status;
    private Integer pauseRequested;
    private String protocolMode;
    private String planJson;
    private String checkpointJson;
    private String lastStableCheckpointJson;
    private Integer lastStableStepNo;
    private String pendingClientToolJson;
    private String trustedToolsJson;
    private String alwaysAskToolsJson;
    private String clientToolsJson;
    private Integer stepCount;
    private Integer maxSteps;
    private Integer compactionCount;
    private Integer tokensSavedByCompaction;
    private Integer totalPromptTokens;
    private Integer totalCompletionTokens;
    private BigDecimal estimatedCostUsd;
    private Long totalLatencyMs;
    private Long finalAnswerMessageId;
    private String finalAnswerText;
    private String citationsJson;
    private String errorMessage;
    @Version
    private Integer version;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getSessionId() { return sessionId; }
    public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getKbId() { return kbId; }
    public void setKbId(Long kbId) { this.kbId = kbId; }
    public Long getProviderId() { return providerId; }
    public void setProviderId(Long providerId) { this.providerId = providerId; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getGoalText() { return goalText; }
    public void setGoalText(String goalText) { this.goalText = goalText; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getPauseRequested() { return pauseRequested; }
    public void setPauseRequested(Integer pauseRequested) { this.pauseRequested = pauseRequested; }
    public String getProtocolMode() { return protocolMode; }
    public void setProtocolMode(String protocolMode) { this.protocolMode = protocolMode; }
    public String getPlanJson() { return planJson; }
    public void setPlanJson(String planJson) { this.planJson = planJson; }
    public String getCheckpointJson() { return checkpointJson; }
    public void setCheckpointJson(String checkpointJson) { this.checkpointJson = checkpointJson; }
    public String getLastStableCheckpointJson() { return lastStableCheckpointJson; }
    public void setLastStableCheckpointJson(String lastStableCheckpointJson) { this.lastStableCheckpointJson = lastStableCheckpointJson; }
    public Integer getLastStableStepNo() { return lastStableStepNo; }
    public void setLastStableStepNo(Integer lastStableStepNo) { this.lastStableStepNo = lastStableStepNo; }
    public String getPendingClientToolJson() { return pendingClientToolJson; }
    public void setPendingClientToolJson(String pendingClientToolJson) { this.pendingClientToolJson = pendingClientToolJson; }
    public String getTrustedToolsJson() { return trustedToolsJson; }
    public void setTrustedToolsJson(String trustedToolsJson) { this.trustedToolsJson = trustedToolsJson; }
    public String getAlwaysAskToolsJson() { return alwaysAskToolsJson; }
    public void setAlwaysAskToolsJson(String alwaysAskToolsJson) { this.alwaysAskToolsJson = alwaysAskToolsJson; }
    public String getClientToolsJson() { return clientToolsJson; }
    public void setClientToolsJson(String clientToolsJson) { this.clientToolsJson = clientToolsJson; }
    public Integer getStepCount() { return stepCount; }
    public void setStepCount(Integer stepCount) { this.stepCount = stepCount; }
    public Integer getMaxSteps() { return maxSteps; }
    public void setMaxSteps(Integer maxSteps) { this.maxSteps = maxSteps; }
    public Integer getCompactionCount() { return compactionCount; }
    public void setCompactionCount(Integer compactionCount) { this.compactionCount = compactionCount; }
    public Integer getTokensSavedByCompaction() { return tokensSavedByCompaction; }
    public void setTokensSavedByCompaction(Integer tokensSavedByCompaction) { this.tokensSavedByCompaction = tokensSavedByCompaction; }
    public Integer getTotalPromptTokens() { return totalPromptTokens; }
    public void setTotalPromptTokens(Integer totalPromptTokens) { this.totalPromptTokens = totalPromptTokens; }
    public Integer getTotalCompletionTokens() { return totalCompletionTokens; }
    public void setTotalCompletionTokens(Integer totalCompletionTokens) { this.totalCompletionTokens = totalCompletionTokens; }
    public BigDecimal getEstimatedCostUsd() { return estimatedCostUsd; }
    public void setEstimatedCostUsd(BigDecimal estimatedCostUsd) { this.estimatedCostUsd = estimatedCostUsd; }
    public Long getTotalLatencyMs() { return totalLatencyMs; }
    public void setTotalLatencyMs(Long totalLatencyMs) { this.totalLatencyMs = totalLatencyMs; }
    public Long getFinalAnswerMessageId() { return finalAnswerMessageId; }
    public void setFinalAnswerMessageId(Long finalAnswerMessageId) { this.finalAnswerMessageId = finalAnswerMessageId; }
    public String getFinalAnswerText() { return finalAnswerText; }
    public void setFinalAnswerText(String finalAnswerText) { this.finalAnswerText = finalAnswerText; }
    public String getCitationsJson() { return citationsJson; }
    public void setCitationsJson(String citationsJson) { this.citationsJson = citationsJson; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
