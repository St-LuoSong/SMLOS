package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.ProviderDtos;
import com.smlos.core.entity.AiCallLog;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.mapper.AiCallLogMapper;
import com.smlos.core.mapper.AiProviderConfigMapper;
import com.smlos.core.security.AesGcmCryptoService;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class AiProviderService {

    public static final String SCOPE_SYSTEM = "SYSTEM";
    public static final String SCOPE_USER = "USER";

    private final AiProviderConfigMapper providerMapper;
    private final AiCallLogMapper callLogMapper;
    private final AesGcmCryptoService cryptoService;
    private final LiteLLMGatewayService gatewayService;

    public AiProviderService(
            AiProviderConfigMapper providerMapper,
            AiCallLogMapper callLogMapper,
            AesGcmCryptoService cryptoService,
            LiteLLMGatewayService gatewayService
    ) {
        this.providerMapper = providerMapper;
        this.callLogMapper = callLogMapper;
        this.cryptoService = cryptoService;
        this.gatewayService = gatewayService;
    }

    public List<ProviderDtos.ProviderResponse> listVisibleProviders(
            AuthenticatedUser currentUser,
            String scopeFilter,
            String capabilityFilter
    ) {
        boolean isAdmin = "ADMIN".equalsIgnoreCase(currentUser.role());
        List<AiProviderConfig> results = new ArrayList<>();

        if (scopeFilter == null || scopeFilter.isBlank() || SCOPE_USER.equalsIgnoreCase(scopeFilter)) {
            LambdaQueryWrapper<AiProviderConfig> userQuery = new LambdaQueryWrapper<AiProviderConfig>()
                    .eq(AiProviderConfig::getScope, SCOPE_USER)
                    .eq(AiProviderConfig::getOwnerUserId, currentUser.userId())
                    .orderByDesc(AiProviderConfig::getIsDefault)
                    .orderByDesc(AiProviderConfig::getUpdatedAt);
            if (capabilityFilter != null && !capabilityFilter.isBlank()) {
                userQuery.eq(AiProviderConfig::getModelCapability, capabilityFilter.trim().toUpperCase());
            }
            results.addAll(providerMapper.selectList(userQuery));
        }

        if (scopeFilter == null || scopeFilter.isBlank() || SCOPE_SYSTEM.equalsIgnoreCase(scopeFilter)) {
            LambdaQueryWrapper<AiProviderConfig> sysQuery = new LambdaQueryWrapper<AiProviderConfig>()
                    .eq(AiProviderConfig::getScope, SCOPE_SYSTEM)
                    .orderByDesc(AiProviderConfig::getIsDefault)
                    .orderByDesc(AiProviderConfig::getUpdatedAt);
            if (!isAdmin) {
                sysQuery.eq(AiProviderConfig::getEnabled, 1);
            }
            if (capabilityFilter != null && !capabilityFilter.isBlank()) {
                sysQuery.eq(AiProviderConfig::getModelCapability, capabilityFilter.trim().toUpperCase());
            }
            results.addAll(providerMapper.selectList(sysQuery));
        }

        return results.stream().map(cfg -> toResponse(cfg, currentUser)).toList();
    }

    @Transactional
    public ProviderDtos.ProviderResponse createProvider(
            AuthenticatedUser currentUser,
            ProviderDtos.CreateProviderRequest request
    ) {
        String scope = request.scope().trim().toUpperCase();
        boolean isAdmin = "ADMIN".equalsIgnoreCase(currentUser.role());
        if (SCOPE_SYSTEM.equals(scope) && !isAdmin) {
            throw BusinessException.forbidden(40302, "仅系统管理员可以配置平台共享 Provider");
        }

        String providerType = request.providerType().trim().toLowerCase();
        String rawApiKey = request.apiKey() != null ? request.apiKey().trim() : "";
        if (!"ollama".equals(providerType) && rawApiKey.isEmpty()) {
            throw BusinessException.badRequest(40030, "非本地 Ollama 模型必须填写 API Key");
        }

        String capability = request.modelCapability().trim().toUpperCase();
        Long ownerId = SCOPE_USER.equals(scope) ? currentUser.userId() : null;
        boolean setAsDefault = Boolean.TRUE.equals(request.isDefault());
        if (setAsDefault) {
            clearDefaultFlag(scope, ownerId, capability);
        }

        AiProviderConfig entity = new AiProviderConfig();
        entity.setScope(scope);
        entity.setOwnerUserId(ownerId);
        entity.setName(request.name().trim());
        entity.setProviderType(providerType);
        entity.setBaseUrl(normalizeBaseUrl(request.baseUrl()));
        entity.setApiKeyEncrypted(cryptoService.encrypt(rawApiKey));
        entity.setApiKeyMasked(cryptoService.maskApiKey(rawApiKey));
        entity.setModelName(request.modelName().trim());
        entity.setModelCapability(capability);
        entity.setSupportsReasoningEffort(Boolean.TRUE.equals(request.supportsReasoningEffort()) ? 1 : 0);
        entity.setIsDefault(setAsDefault ? 1 : 0);
        entity.setDailyTokenSoftLimit(SCOPE_SYSTEM.equals(scope) ? request.dailyTokenSoftLimit() : null);
        entity.setMonthlyTokenSoftLimit(SCOPE_SYSTEM.equals(scope) ? request.monthlyTokenSoftLimit() : null);
        entity.setEnabled(request.enabled() == null || request.enabled() ? 1 : 0);
        entity.setLastTestStatus("UNTESTED");
        providerMapper.insert(entity);

        return toResponse(providerMapper.selectById(entity.getId()), currentUser);
    }

    @Transactional
    public ProviderDtos.ProviderResponse updateProvider(
            AuthenticatedUser currentUser,
            Long providerId,
            ProviderDtos.UpdateProviderRequest request
    ) {
        AiProviderConfig existing = requireEditableProvider(currentUser, providerId);
        String capability = request.modelCapability().trim().toUpperCase();
        boolean setAsDefault = Boolean.TRUE.equals(request.isDefault());
        if (setAsDefault) {
            clearDefaultFlag(existing.getScope(), existing.getOwnerUserId(), capability);
        }

        existing.setName(request.name().trim());
        existing.setProviderType(request.providerType().trim().toLowerCase());
        existing.setBaseUrl(normalizeBaseUrl(request.baseUrl()));
        existing.setModelName(request.modelName().trim());
        existing.setModelCapability(capability);
        existing.setSupportsReasoningEffort(Boolean.TRUE.equals(request.supportsReasoningEffort()) ? 1 : 0);
        existing.setIsDefault(setAsDefault ? 1 : 0);
        if (SCOPE_SYSTEM.equals(existing.getScope())) {
            existing.setDailyTokenSoftLimit(request.dailyTokenSoftLimit());
            existing.setMonthlyTokenSoftLimit(request.monthlyTokenSoftLimit());
        }
        if (request.enabled() != null) {
            existing.setEnabled(request.enabled() ? 1 : 0);
        }
        if (request.apiKey() != null && !request.apiKey().isBlank()) {
            String rawKey = request.apiKey().trim();
            existing.setApiKeyEncrypted(cryptoService.encrypt(rawKey));
            existing.setApiKeyMasked(cryptoService.maskApiKey(rawKey));
            existing.setLastTestStatus("UNTESTED");
        }

        providerMapper.updateById(existing);
        return toResponse(providerMapper.selectById(providerId), currentUser);
    }

    @Transactional
    public ProviderDtos.ProviderResponse toggleProvider(AuthenticatedUser currentUser, Long providerId) {
        AiProviderConfig existing = requireEditableProvider(currentUser, providerId);
        existing.setEnabled(Integer.valueOf(1).equals(existing.getEnabled()) ? 0 : 1);
        providerMapper.updateById(existing);
        return toResponse(providerMapper.selectById(providerId), currentUser);
    }

    @Transactional
    public ProviderDtos.ProviderResponse setDefaultProvider(AuthenticatedUser currentUser, Long providerId) {
        AiProviderConfig existing = requireEditableProvider(currentUser, providerId);
        clearDefaultFlag(existing.getScope(), existing.getOwnerUserId(), existing.getModelCapability());
        existing.setIsDefault(1);
        providerMapper.updateById(existing);
        return toResponse(providerMapper.selectById(providerId), currentUser);
    }

    @Transactional
    public void deleteProvider(AuthenticatedUser currentUser, Long providerId) {
        AiProviderConfig existing = requireEditableProvider(currentUser, providerId);
        providerMapper.deleteById(existing.getId());
    }

    public ProviderDtos.ProviderTestResponse testProviderConnection(AuthenticatedUser currentUser, Long providerId) {
        AiProviderConfig provider = requireUsableProvider(currentUser, providerId);
        // 测试平台共享 Provider 时同样检验当前用户的软限额
        if (SCOPE_SYSTEM.equals(provider.getScope()) && !"ADMIN".equalsIgnoreCase(currentUser.role())) {
            enforceSystemQuota(currentUser.userId(), provider, "CONNECTION_TEST");
        }

        String decryptedKey = cryptoService.decrypt(provider.getApiKeyEncrypted());
        LiteLLMGatewayService.GatewayProbeResult probe = gatewayService.testConnection(provider, decryptedKey);

        LocalDateTime testedAt = LocalDateTime.now();
        provider.setLastTestStatus(probe.success() ? "SUCCESS" : "FAILED");
        provider.setLastTestedAt(testedAt);
        providerMapper.updateById(provider);

        recordCallLog(
                currentUser.userId(),
                provider,
                "CONNECTION_TEST",
                probe.promptTokens(),
                probe.completionTokens(),
                probe.totalTokens(),
                probe.latencyMs(),
                probe.success() ? "SUCCESS" : "FAILED",
                probe.errorMessage()
        );

        return new ProviderDtos.ProviderTestResponse(
                String.valueOf(provider.getId()),
                probe.success(),
                probe.latencyMs(),
                probe.promptTokens(),
                probe.completionTokens(),
                probe.totalTokens(),
                probe.responsePreview(),
                probe.errorMessage(),
                testedAt
        );
    }

    public ProviderDtos.QuotaSummaryResponse getQuotaSummary(AuthenticatedUser currentUser) {
        LocalDateTime startOfToday = LocalDate.now().atStartOfDay();
        LocalDateTime startOfMonth = LocalDate.now().withDayOfMonth(1).atStartOfDay();

        long sysDaily = callLogMapper.sumTokensSince(currentUser.userId(), SCOPE_SYSTEM, startOfToday);
        long sysMonthly = callLogMapper.sumTokensSince(currentUser.userId(), SCOPE_SYSTEM, startOfMonth);
        long userDaily = callLogMapper.sumTokensSince(currentUser.userId(), SCOPE_USER, startOfToday);
        long userMonthly = callLogMapper.sumTokensSince(currentUser.userId(), SCOPE_USER, startOfMonth);

        Long personalCount = providerMapper.selectCount(
                new LambdaQueryWrapper<AiProviderConfig>()
                        .eq(AiProviderConfig::getScope, SCOPE_USER)
                        .eq(AiProviderConfig::getOwnerUserId, currentUser.userId())
                        .eq(AiProviderConfig::getEnabled, 1)
        );

        List<AiProviderConfig> systemProviders = providerMapper.selectList(
                new LambdaQueryWrapper<AiProviderConfig>()
                        .eq(AiProviderConfig::getScope, SCOPE_SYSTEM)
                        .eq(AiProviderConfig::getEnabled, 1)
                        .orderByDesc(AiProviderConfig::getIsDefault)
                        .orderByAsc(AiProviderConfig::getModelCapability)
        );

        boolean anyExceeded = false;
        List<ProviderDtos.ProviderQuotaItem> quotaItems = new ArrayList<>();
        for (AiProviderConfig sp : systemProviders) {
            long pDaily = callLogMapper.sumProviderTokensSince(currentUser.userId(), sp.getId(), startOfToday);
            long pMonthly = callLogMapper.sumProviderTokensSince(currentUser.userId(), sp.getId(), startOfMonth);
            boolean dailyExceeded = sp.getDailyTokenSoftLimit() != null && pDaily >= sp.getDailyTokenSoftLimit();
            boolean monthlyExceeded = sp.getMonthlyTokenSoftLimit() != null && pMonthly >= sp.getMonthlyTokenSoftLimit();
            if (dailyExceeded || monthlyExceeded) {
                anyExceeded = true;
            }
            quotaItems.add(new ProviderDtos.ProviderQuotaItem(
                    String.valueOf(sp.getId()),
                    sp.getName(),
                    sp.getModelName(),
                    sp.getModelCapability(),
                    pDaily,
                    sp.getDailyTokenSoftLimit(),
                    dailyExceeded,
                    pMonthly,
                    sp.getMonthlyTokenSoftLimit(),
                    monthlyExceeded
            ));
        }

        return new ProviderDtos.QuotaSummaryResponse(
                sysDaily,
                sysMonthly,
                userDaily,
                userMonthly,
                personalCount != null ? personalCount : 0L,
                anyExceeded,
                quotaItems
        );
    }

    public List<ProviderDtos.CallLogResponse> listCallLogs(
            AuthenticatedUser currentUser,
            String scopeFilter,
            boolean allUsers,
            int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        boolean isAdmin = "ADMIN".equalsIgnoreCase(currentUser.role());

        LambdaQueryWrapper<AiCallLog> query = new LambdaQueryWrapper<AiCallLog>()
                .orderByDesc(AiCallLog::getCreatedAt)
                .last("LIMIT " + safeLimit);

        if (!(isAdmin && allUsers)) {
            query.eq(AiCallLog::getUserId, currentUser.userId());
        }
        if (scopeFilter != null && !scopeFilter.isBlank()) {
            query.eq(AiCallLog::getScope, scopeFilter.trim().toUpperCase());
        }

        return callLogMapper.selectList(query).stream()
                .map(log -> new ProviderDtos.CallLogResponse(
                        String.valueOf(log.getId()),
                        String.valueOf(log.getUserId()),
                        log.getProviderId() != null ? String.valueOf(log.getProviderId()) : null,
                        log.getScope(),
                        log.getModelName(),
                        log.getScene(),
                        log.getPromptTokens() != null ? log.getPromptTokens() : 0,
                        log.getCompletionTokens() != null ? log.getCompletionTokens() : 0,
                        log.getTotalTokens() != null ? log.getTotalTokens() : 0,
                        log.getLatencyMs() != null ? log.getLatencyMs() : 0,
                        log.getStatus(),
                        log.getErrorMessage(),
                        log.getCreatedAt()
                ))
                .toList();
    }

    /**
     * 供后续 M1/M2/M3 业务模块（RAG 问答、Vision 解析、AI 出题/批改）统一解析可用模型凭据并执行软限额校验。
     */
    public ResolvedProviderRuntime resolveRuntimeProvider(
            AuthenticatedUser currentUser,
            String capability,
            Long preferredProviderId,
            String scene
    ) {
        AiProviderConfig selected;
        if (preferredProviderId != null) {
            selected = requireUsableProvider(currentUser, preferredProviderId);
            if (!Integer.valueOf(1).equals(selected.getEnabled())) {
                throw BusinessException.badRequest(40031, "所选 AI 模型已禁用，请切换其他可用模型");
            }
        } else {
            selected = findBestProviderForCapability(currentUser.userId(), capability.toUpperCase());
            if (selected == null) {
                throw BusinessException.notFound(40410, "尚未配置可用的 " + capability + " 类型 AI 模型，请前往 AI 模型配置中心添加");
            }
        }

        if (SCOPE_SYSTEM.equals(selected.getScope())) {
            enforceSystemQuota(currentUser.userId(), selected, scene);
        }

        return new ResolvedProviderRuntime(
                selected,
                gatewayService.resolveLitellmModel(selected.getProviderType(), selected.getModelName(), selected.getModelCapability()),
                cryptoService.decrypt(selected.getApiKeyEncrypted())
        );
    }

    public void enforceSystemQuota(Long userId, AiProviderConfig provider, String scene) {
        if (!SCOPE_SYSTEM.equals(provider.getScope())) {
            return;
        }
        if (provider.getDailyTokenSoftLimit() != null && provider.getDailyTokenSoftLimit() > 0) {
            long todayTokens = callLogMapper.sumProviderTokensSince(userId, provider.getId(), LocalDate.now().atStartOfDay());
            if (todayTokens >= provider.getDailyTokenSoftLimit()) {
                String msg = "平台共享模型「" + provider.getName() + "」今日 Token 软限额（"
                        + provider.getDailyTokenSoftLimit() + "）已达上限，请前往【AI 模型配置中心】配置并切换个人私有 API Key 继续使用";
                recordCallLog(userId, provider, scene, 0, 0, 0, 0, "QUOTA_EXCEEDED", msg);
                throw BusinessException.tooManyRequests(42901, msg);
            }
        }
        if (provider.getMonthlyTokenSoftLimit() != null && provider.getMonthlyTokenSoftLimit() > 0) {
            long monthTokens = callLogMapper.sumProviderTokensSince(
                    userId, provider.getId(), LocalDate.now().withDayOfMonth(1).atStartOfDay()
            );
            if (monthTokens >= provider.getMonthlyTokenSoftLimit()) {
                String msg = "平台共享模型「" + provider.getName() + "」本月 Token 软限额（"
                        + provider.getMonthlyTokenSoftLimit() + "）已达上限，请前往【AI 模型配置中心】配置并切换个人私有 API Key 继续使用";
                recordCallLog(userId, provider, scene, 0, 0, 0, 0, "QUOTA_EXCEEDED", msg);
                throw BusinessException.tooManyRequests(42901, msg);
            }
        }
    }

    public void recordCallLog(
            Long userId,
            AiProviderConfig provider,
            String scene,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            int latencyMs,
            String status,
            String errorMessage
    ) {
        AiCallLog log = new AiCallLog();
        log.setUserId(userId);
        log.setProviderId(provider != null ? provider.getId() : null);
        log.setScope(provider != null ? provider.getScope() : SCOPE_USER);
        log.setModelName(provider != null ? provider.getModelName() : "unknown");
        log.setScene(scene);
        log.setPromptTokens(promptTokens);
        log.setCompletionTokens(completionTokens);
        log.setTotalTokens(totalTokens);
        log.setLatencyMs(latencyMs);
        log.setStatus(status);
        log.setErrorMessage(errorMessage != null && errorMessage.length() > 500
                ? errorMessage.substring(0, 500)
                : errorMessage);
        callLogMapper.insert(log);
    }

    private AiProviderConfig findBestProviderForCapability(Long userId, String capability) {
        AiProviderConfig userProvider = providerMapper.selectOne(
                new LambdaQueryWrapper<AiProviderConfig>()
                        .eq(AiProviderConfig::getScope, SCOPE_USER)
                        .eq(AiProviderConfig::getOwnerUserId, userId)
                        .eq(AiProviderConfig::getModelCapability, capability)
                        .eq(AiProviderConfig::getEnabled, 1)
                        .orderByDesc(AiProviderConfig::getIsDefault)
                        .orderByDesc(AiProviderConfig::getUpdatedAt)
                        .last("LIMIT 1")
        );
        if (userProvider != null) {
            return userProvider;
        }
        return providerMapper.selectOne(
                new LambdaQueryWrapper<AiProviderConfig>()
                        .eq(AiProviderConfig::getScope, SCOPE_SYSTEM)
                        .eq(AiProviderConfig::getModelCapability, capability)
                        .eq(AiProviderConfig::getEnabled, 1)
                        .orderByDesc(AiProviderConfig::getIsDefault)
                        .orderByDesc(AiProviderConfig::getUpdatedAt)
                        .last("LIMIT 1")
        );
    }

    private AiProviderConfig requireEditableProvider(AuthenticatedUser currentUser, Long providerId) {
        AiProviderConfig existing = providerMapper.selectById(providerId);
        if (existing == null) {
            throw BusinessException.notFound(40403, "AI Provider 配置不存在");
        }
        boolean isAdmin = "ADMIN".equalsIgnoreCase(currentUser.role());
        if (SCOPE_SYSTEM.equals(existing.getScope())) {
            if (!isAdmin) {
                throw BusinessException.forbidden(40302, "无权修改平台共享 AI Provider");
            }
            return existing;
        }
        if (!currentUser.userId().equals(existing.getOwnerUserId())) {
            throw BusinessException.forbidden(40303, "无权访问或修改其他用户的私有 AI Provider");
        }
        return existing;
    }

    private AiProviderConfig requireUsableProvider(AuthenticatedUser currentUser, Long providerId) {
        AiProviderConfig existing = providerMapper.selectById(providerId);
        if (existing == null) {
            throw BusinessException.notFound(40403, "AI Provider 配置不存在");
        }
        boolean isAdmin = "ADMIN".equalsIgnoreCase(currentUser.role());
        if (SCOPE_SYSTEM.equals(existing.getScope())) {
            if (!isAdmin && !Integer.valueOf(1).equals(existing.getEnabled())) {
                throw BusinessException.forbidden(40304, "该平台共享模型已停用");
            }
            return existing;
        }
        if (!currentUser.userId().equals(existing.getOwnerUserId())) {
            throw BusinessException.forbidden(40303, "无权使用其他用户的私有 AI Provider");
        }
        return existing;
    }

    private void clearDefaultFlag(String scope, Long ownerUserId, String capability) {
        LambdaUpdateWrapper<AiProviderConfig> wrapper = new LambdaUpdateWrapper<AiProviderConfig>()
                .eq(AiProviderConfig::getScope, scope)
                .eq(AiProviderConfig::getModelCapability, capability)
                .set(AiProviderConfig::getIsDefault, 0);
        if (SCOPE_USER.equals(scope)) {
            wrapper.eq(AiProviderConfig::getOwnerUserId, ownerUserId);
        } else {
            wrapper.isNull(AiProviderConfig::getOwnerUserId);
        }
        providerMapper.update(null, wrapper);
    }

    private ProviderDtos.ProviderResponse toResponse(AiProviderConfig cfg, AuthenticatedUser currentUser) {
        boolean isAdmin = "ADMIN".equalsIgnoreCase(currentUser.role());
        boolean editable = SCOPE_SYSTEM.equals(cfg.getScope())
                ? isAdmin
                : currentUser.userId().equals(cfg.getOwnerUserId());
        return new ProviderDtos.ProviderResponse(
                String.valueOf(cfg.getId()),
                cfg.getScope(),
                cfg.getOwnerUserId() != null ? String.valueOf(cfg.getOwnerUserId()) : null,
                cfg.getName(),
                cfg.getProviderType(),
                cfg.getBaseUrl(),
                cfg.getApiKeyMasked(),
                cfg.getModelName(),
                gatewayService.resolveLitellmModel(cfg.getProviderType(), cfg.getModelName(), cfg.getModelCapability()),
                cfg.getModelCapability(),
                Integer.valueOf(1).equals(cfg.getSupportsReasoningEffort()),
                Integer.valueOf(1).equals(cfg.getIsDefault()),
                cfg.getDailyTokenSoftLimit(),
                cfg.getMonthlyTokenSoftLimit(),
                Integer.valueOf(1).equals(cfg.getEnabled()),
                editable,
                cfg.getLastTestStatus() != null ? cfg.getLastTestStatus() : "UNTESTED",
                cfg.getLastTestedAt(),
                cfg.getCreatedAt(),
                cfg.getUpdatedAt()
        );
    }

    private String normalizeBaseUrl(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        try {
            java.net.URI uri = java.net.URI.create(trimmed);
            String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(java.util.Locale.ROOT) : "";
            String host = uri.getHost() != null ? uri.getHost().toLowerCase(java.util.Locale.ROOT) : "";
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw BusinessException.badRequest(40014, "模型网关 Base URL 仅支持 http/https 协议");
            }
            if (host.isBlank()
                    || host.equals("169.254.169.254")
                    || host.startsWith("169.254.")
                    || host.equals("metadata.google.internal")
                    || host.equals("metadata.goog")
                    || host.equals("0.0.0.0")) {
                throw BusinessException.badRequest(40015, "不允许将模型网关 Base URL 指向云元数据或非法地址");
            }
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(40014, "模型网关 Base URL 格式不合法：" + ex.getMessage());
        }
        return trimmed;
    }

    public record ResolvedProviderRuntime(
            AiProviderConfig config,
            String litellmModel,
            String decryptedApiKey
    ) {}
}
