package com.smlos.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.dto.ProviderDtos;
import com.smlos.core.entity.AiCallLog;
import com.smlos.core.entity.AiProviderConfig;
import com.smlos.core.mapper.AiCallLogMapper;
import com.smlos.core.mapper.AiProviderConfigMapper;
import com.smlos.core.security.AesGcmCryptoService;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.service.AiProviderService;
import com.smlos.core.service.LiteLLMGatewayService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiProviderServiceTest {

    @Mock
    private AiProviderConfigMapper providerMapper;
    @Mock
    private AiCallLogMapper callLogMapper;

    private AesGcmCryptoService cryptoService;
    private LiteLLMGatewayService gatewayService;
    private AiProviderService providerService;

    @BeforeEach
    void setUp() {
        SmlosProperties props = new SmlosProperties(
                new SmlosProperties.Brand("SMLOS 智学助手"),
                new SmlosProperties.Cors(List.of("http://localhost:5173")),
                null,
                null,
                new SmlosProperties.Litellm("http://127.0.0.1:4000", "test-master-key"),
                new SmlosProperties.Crypto("unit-test-provider-aes256-key-32bytes"),
                null
        );
        cryptoService = new AesGcmCryptoService(props);
        gatewayService = new LiteLLMGatewayService(props, new ObjectMapper());
        providerService = new AiProviderService(providerMapper, callLogMapper, cryptoService, gatewayService);
    }

    @Test
    void aesGcmEncryptDecryptRoundTripUsesRandomIvAndMasksKey() {
        String raw = "sk-proj-secret-abcdef1234567890";
        String enc1 = cryptoService.encrypt(raw);
        String enc2 = cryptoService.encrypt(raw);

        assertThat(enc1).startsWith("v1:");
        assertThat(enc1).isNotEqualTo(enc2);
        assertThat(enc1).doesNotContain(raw);
        assertThat(cryptoService.decrypt(enc1)).isEqualTo(raw);
        assertThat(cryptoService.decrypt(enc2)).isEqualTo(raw);

        String masked = cryptoService.maskApiKey(raw);
        assertThat(masked).isEqualTo("sk-pro****7890");
        assertThat(masked).doesNotContain("abcdef");
    }

    @Test
    void regularUserCannotCreateSystemProvider() {
        AuthenticatedUser regularUser = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        ProviderDtos.CreateProviderRequest req = new ProviderDtos.CreateProviderRequest(
                "SYSTEM", "Platform GPT", "openai", "https://api.openai.com/v1",
                "sk-1234567890abcd", "gpt-4o-mini", "CHAT", false, true, 100000L, 1000000L, true
        );

        assertThatThrownBy(() -> providerService.createProvider(regularUser, req))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40302);
                });
    }

    @Test
    void userCannotModifyAnotherUsersPrivateProvider() {
        AiProviderConfig bobProvider = new AiProviderConfig();
        bobProvider.setId(500L);
        bobProvider.setScope("USER");
        bobProvider.setOwnerUserId(202L);
        when(providerMapper.selectById(500L)).thenReturn(bobProvider);

        AuthenticatedUser alice = new AuthenticatedUser(101L, "alice", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        assertThatThrownBy(() -> providerService.deleteProvider(alice, 500L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(be.getCode()).isEqualTo(40303);
                });
    }

    @Test
    void systemDailyQuotaExceededThrows429AndRecordsAuditLog() {
        AiProviderConfig sysProvider = new AiProviderConfig();
        sysProvider.setId(700L);
        sysProvider.setScope("SYSTEM");
        sysProvider.setName("Platform DeepSeek");
        sysProvider.setModelName("deepseek-chat");
        sysProvider.setDailyTokenSoftLimit(5000L);

        when(callLogMapper.sumProviderTokensSince(eq(101L), eq(700L), any())).thenReturn(5000L);

        assertThatThrownBy(() -> providerService.enforceSystemQuota(101L, sysProvider, "CHAT"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(be.getCode()).isEqualTo(42901);
                    assertThat(be.getMessage()).contains("个人私有 API Key");
                });

        ArgumentCaptor<AiCallLog> captor = ArgumentCaptor.forClass(AiCallLog.class);
        verify(callLogMapper).insert(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("QUOTA_EXCEEDED");
        assertThat(captor.getValue().getScope()).isEqualTo("SYSTEM");
    }

    @Test
    void litellmRouteModelMappingCoversAllProviders() {
        assertThat(gatewayService.resolveLitellmModel("openai_compatible", "qwen2.5-72b", "CHAT"))
                .isEqualTo("openai/qwen2.5-72b");
        assertThat(gatewayService.resolveLitellmModel("deepseek", "deepseek-reasoner", "REASONING"))
                .isEqualTo("deepseek/deepseek-reasoner");
        assertThat(gatewayService.resolveLitellmModel("anthropic", "claude-3-7-sonnet", "CHAT"))
                .isEqualTo("anthropic/claude-3-7-sonnet");
        assertThat(gatewayService.resolveLitellmModel("gemini", "gemini-2.5-flash", "VISION"))
                .isEqualTo("gemini/gemini-2.5-flash");
        assertThat(gatewayService.resolveLitellmModel("ollama", "qwen2.5:7b", "CHAT"))
                .isEqualTo("ollama_chat/qwen2.5:7b");
        assertThat(gatewayService.resolveLitellmModel("ollama", "bge-m3", "EMBEDDING"))
                .isEqualTo("ollama/bge-m3");
        assertThat(gatewayService.resolveLitellmModel("cohere", "rerank-v3.5", "RERANKER"))
                .isEqualTo("cohere/rerank-v3.5");
        assertThat(gatewayService.resolveLitellmModel("openai", "openai/gpt-4o", "CHAT"))
                .isEqualTo("openai/gpt-4o");
    }
}
