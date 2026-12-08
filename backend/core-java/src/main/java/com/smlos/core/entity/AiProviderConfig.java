package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("ai_provider_config")
public class AiProviderConfig {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String scope;
    private Long ownerUserId;
    private String name;
    private String providerType;
    private String baseUrl;
    private String apiKeyEncrypted;
    private String apiKeyMasked;
    private String modelName;
    private String modelCapability;
    private Integer supportsReasoningEffort;
    private Integer isDefault;
    private Long dailyTokenSoftLimit;
    private Long monthlyTokenSoftLimit;
    private Integer enabled;
    private String lastTestStatus;
    private LocalDateTime lastTestedAt;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public Long getOwnerUserId() {
        return ownerUserId;
    }

    public void setOwnerUserId(Long ownerUserId) {
        this.ownerUserId = ownerUserId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getProviderType() {
        return providerType;
    }

    public void setProviderType(String providerType) {
        this.providerType = providerType;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKeyEncrypted() {
        return apiKeyEncrypted;
    }

    public void setApiKeyEncrypted(String apiKeyEncrypted) {
        this.apiKeyEncrypted = apiKeyEncrypted;
    }

    public String getApiKeyMasked() {
        return apiKeyMasked;
    }

    public void setApiKeyMasked(String apiKeyMasked) {
        this.apiKeyMasked = apiKeyMasked;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public String getModelCapability() {
        return modelCapability;
    }

    public void setModelCapability(String modelCapability) {
        this.modelCapability = modelCapability;
    }

    public Integer getSupportsReasoningEffort() {
        return supportsReasoningEffort;
    }

    public void setSupportsReasoningEffort(Integer supportsReasoningEffort) {
        this.supportsReasoningEffort = supportsReasoningEffort;
    }

    public Integer getIsDefault() {
        return isDefault;
    }

    public void setIsDefault(Integer isDefault) {
        this.isDefault = isDefault;
    }

    public Long getDailyTokenSoftLimit() {
        return dailyTokenSoftLimit;
    }

    public void setDailyTokenSoftLimit(Long dailyTokenSoftLimit) {
        this.dailyTokenSoftLimit = dailyTokenSoftLimit;
    }

    public Long getMonthlyTokenSoftLimit() {
        return monthlyTokenSoftLimit;
    }

    public void setMonthlyTokenSoftLimit(Long monthlyTokenSoftLimit) {
        this.monthlyTokenSoftLimit = monthlyTokenSoftLimit;
    }

    public Integer getEnabled() {
        return enabled;
    }

    public void setEnabled(Integer enabled) {
        this.enabled = enabled;
    }

    public String getLastTestStatus() {
        return lastTestStatus;
    }

    public void setLastTestStatus(String lastTestStatus) {
        this.lastTestStatus = lastTestStatus;
    }

    public LocalDateTime getLastTestedAt() {
        return lastTestedAt;
    }

    public void setLastTestedAt(LocalDateTime lastTestedAt) {
        this.lastTestedAt = lastTestedAt;
    }

    public Integer getDeleted() {
        return deleted;
    }

    public void setDeleted(Integer deleted) {
        this.deleted = deleted;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
