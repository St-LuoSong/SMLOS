package com.smlos.core.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class ProviderDtos {

    private ProviderDtos() {
    }

    public record CreateProviderRequest(
            @NotBlank(message = "归属作用域不能为空")
            @Pattern(regexp = "^(SYSTEM|USER)$", message = "归属作用域仅支持 SYSTEM 或 USER")
            String scope,

            @NotBlank(message = "展示名称不能为空")
            @Size(min = 1, max = 100, message = "展示名称不能超过 100 字")
            String name,

            @NotBlank(message = "厂商协议类型不能为空")
            @Pattern(
                    regexp = "^(openai|anthropic|gemini|deepseek|ollama|openai_compatible|cohere|jina_ai)$",
                    message = "不支持的厂商协议类型"
            )
            String providerType,

            @NotBlank(message = "API Base URL 不能为空")
            @Size(max = 512, message = "Base URL 长度不能超过 512 位")
            String baseUrl,

            @Size(max = 2048, message = "API Key 长度超出限制")
            String apiKey,

            @NotBlank(message = "模型标识不能为空")
            @Size(min = 1, max = 128, message = "模型标识不能超过 128 位")
            String modelName,

            @NotBlank(message = "模型能力分类不能为空")
            @Pattern(
                    regexp = "^(CHAT|REASONING|EMBEDDING|RERANKER|VISION)$",
                    message = "能力分类仅支持 CHAT / REASONING / EMBEDDING / RERANKER / VISION"
            )
            String modelCapability,

            Boolean supportsReasoningEffort,
            Boolean isDefault,

            @Min(value = 1, message = "每日软限额必须为正整数")
            Long dailyTokenSoftLimit,

            @Min(value = 1, message = "每月软限额必须为正整数")
            Long monthlyTokenSoftLimit,

            Boolean enabled
    ) {}

    public record UpdateProviderRequest(
            @NotBlank(message = "展示名称不能为空")
            @Size(min = 1, max = 100, message = "展示名称不能超过 100 字")
            String name,

            @NotBlank(message = "厂商协议类型不能为空")
            @Pattern(
                    regexp = "^(openai|anthropic|gemini|deepseek|ollama|openai_compatible|cohere|jina_ai)$",
                    message = "不支持的厂商协议类型"
            )
            String providerType,

            @NotBlank(message = "API Base URL 不能为空")
            @Size(max = 512, message = "Base URL 长度不能超过 512 位")
            String baseUrl,

            @Size(max = 2048, message = "API Key 长度超出限制")
            String apiKey,

            @NotBlank(message = "模型标识不能为空")
            @Size(min = 1, max = 128, message = "模型标识不能超过 128 位")
            String modelName,

            @NotBlank(message = "模型能力分类不能为空")
            @Pattern(
                    regexp = "^(CHAT|REASONING|EMBEDDING|RERANKER|VISION)$",
                    message = "能力分类仅支持 CHAT / REASONING / EMBEDDING / RERANKER / VISION"
            )
            String modelCapability,

            Boolean supportsReasoningEffort,
            Boolean isDefault,

            @Min(value = 1, message = "每日软限额必须为正整数")
            Long dailyTokenSoftLimit,

            @Min(value = 1, message = "每月软限额必须为正整数")
            Long monthlyTokenSoftLimit,

            Boolean enabled
    ) {}

    public record ProviderResponse(
            String id,
            String scope,
            String ownerUserId,
            String name,
            String providerType,
            String baseUrl,
            String apiKeyMasked,
            String modelName,
            String litellmRouteModel,
            String modelCapability,
            boolean supportsReasoningEffort,
            boolean isDefault,
            Long dailyTokenSoftLimit,
            Long monthlyTokenSoftLimit,
            boolean enabled,
            boolean editable,
            String lastTestStatus,
            LocalDateTime lastTestedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record ProviderTestResponse(
            String providerId,
            boolean success,
            int latencyMs,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            String responsePreview,
            String errorMessage,
            LocalDateTime testedAt
    ) {}

    public record ProviderQuotaItem(
            String providerId,
            String providerName,
            String modelName,
            String modelCapability,
            long dailyUsedTokens,
            Long dailySoftLimit,
            boolean dailyExceeded,
            long monthlyUsedTokens,
            Long monthlySoftLimit,
            boolean monthlyExceeded
    ) {}

    public record QuotaSummaryResponse(
            long systemDailyUsedTokens,
            long systemMonthlyUsedTokens,
            long userDailyUsedTokens,
            long userMonthlyUsedTokens,
            long personalProviderCount,
            boolean anySystemLimitExceeded,
            List<ProviderQuotaItem> systemProviders
    ) {}

    public record CallLogResponse(
            String id,
            String userId,
            String providerId,
            String scope,
            String modelName,
            String scene,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            int latencyMs,
            String status,
            String errorMessage,
            LocalDateTime createdAt
    ) {}
}
