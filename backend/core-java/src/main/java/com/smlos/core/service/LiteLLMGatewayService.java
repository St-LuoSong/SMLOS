package com.smlos.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.entity.AiProviderConfig;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class LiteLLMGatewayService {

    private final SmlosProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public LiteLLMGatewayService(SmlosProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(25));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public String resolveLitellmModel(String providerType, String modelName, String capability) {
        String cleanModel = modelName != null ? modelName.trim() : "";
        if (cleanModel.contains("/")) {
            return cleanModel;
        }
        String type = providerType != null ? providerType.trim().toLowerCase() : "openai";
        return switch (type) {
            case "openai", "openai_compatible" -> "openai/" + cleanModel;
            case "deepseek" -> "deepseek/" + cleanModel;
            case "anthropic" -> "anthropic/" + cleanModel;
            case "gemini" -> "gemini/" + cleanModel;
            case "ollama" -> ("EMBEDDING".equalsIgnoreCase(capability) ? "ollama/" : "ollama_chat/") + cleanModel;
            case "cohere" -> "cohere/" + cleanModel;
            case "jina_ai" -> "jina_ai/" + cleanModel;
            default -> "openai/" + cleanModel;
        };
    }

    public GatewayProbeResult testConnection(AiProviderConfig config, String decryptedApiKey) {
        long startNanos = System.nanoTime();
        String baseUrl = properties.litellm() != null && properties.litellm().baseUrl() != null
                ? properties.litellm().baseUrl().replaceAll("/+$", "")
                : "http://localhost:4000";
        String masterKey = properties.litellm() != null && properties.litellm().masterKey() != null
                ? properties.litellm().masterKey()
                : "";

        String capability = config.getModelCapability() != null ? config.getModelCapability().toUpperCase() : "CHAT";
        String routeModel = resolveLitellmModel(config.getProviderType(), config.getModelName(), capability);

        String endpoint;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", routeModel);
        if (config.getBaseUrl() != null && !config.getBaseUrl().isBlank()) {
            body.put("api_base", config.getBaseUrl().trim());
        }
        if (decryptedApiKey != null && !decryptedApiKey.isBlank()) {
            body.put("api_key", decryptedApiKey.trim());
        } else if ("ollama".equalsIgnoreCase(config.getProviderType())) {
            body.put("api_key", "ollama-local");
        }

        if ("EMBEDDING".equals(capability)) {
            endpoint = "/v1/embeddings";
            body.put("input", "SMLOS connectivity probe");
        } else if ("RERANKER".equals(capability)) {
            endpoint = "/v1/rerank";
            body.put("query", "SMLOS probe");
            body.put("documents", List.of("SMLOS knowledge management platform"));
            body.put("top_n", 1);
        } else {
            endpoint = "/v1/chat/completions";
            body.put("messages", List.of(Map.of("role", "user", "content", "Reply with OK")));
            body.put("max_tokens", 16);
            body.put("temperature", 0);
        }

        try {
            String rawResponse = restClient.post()
                    .uri(baseUrl + endpoint)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + masterKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            int latencyMs = (int) Math.max(1, (System.nanoTime() - startNanos) / 1_000_000L);
            return parseSuccessResponse(capability, rawResponse, latencyMs);
        } catch (RestClientResponseException ex) {
            int latencyMs = (int) Math.max(1, (System.nanoTime() - startNanos) / 1_000_000L);
            String errMsg = extractErrorMessage(ex.getStatusCode().value(), ex.getResponseBodyAsString());
            return new GatewayProbeResult(false, latencyMs, 0, 0, 0, null, errMsg);
        } catch (Exception ex) {
            int latencyMs = (int) Math.max(1, (System.nanoTime() - startNanos) / 1_000_000L);
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return new GatewayProbeResult(false, latencyMs, 0, 0, 0, null, truncate(msg, 480));
        }
    }

    private GatewayProbeResult parseSuccessResponse(String capability, String rawResponse, int latencyMs) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return new GatewayProbeResult(true, latencyMs, 0, 0, 0, "OK", null);
        }
        try {
            JsonNode root = objectMapper.readTree(rawResponse);
            JsonNode usage = root.path("usage");
            int promptTokens = usage.path("prompt_tokens").asInt(0);
            int completionTokens = usage.path("completion_tokens").asInt(0);
            int totalTokens = usage.path("total_tokens").asInt(promptTokens + completionTokens);

            String preview;
            if ("EMBEDDING".equals(capability)) {
                int dims = root.path("data").path(0).path("embedding").size();
                preview = "Embedding 维度: " + dims;
            } else if ("RERANKER".equals(capability)) {
                int count = root.path("results").size();
                preview = "Rerank 返回结果数: " + count;
            } else {
                String content = root.path("choices").path(0).path("message").path("content").asText("");
                preview = content.isBlank() ? "连接成功（响应有效）" : truncate(content.trim(), 160);
            }
            return new GatewayProbeResult(true, latencyMs, promptTokens, completionTokens, totalTokens, preview, null);
        } catch (Exception ignored) {
            return new GatewayProbeResult(true, latencyMs, 0, 0, 0, "连接成功", null);
        }
    }

    private String extractErrorMessage(int statusCode, String responseBody) {
        if (responseBody != null && !responseBody.isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(responseBody);
                String msg = root.path("error").path("message").asText("");
                if (msg.isBlank()) {
                    msg = root.path("detail").asText("");
                }
                if (!msg.isBlank()) {
                    return truncate("HTTP " + statusCode + ": " + msg, 480);
                }
            } catch (Exception ignored) {
                // fall through
            }
            return truncate("HTTP " + statusCode + ": " + responseBody, 480);
        }
        return "HTTP " + statusCode + ": 上游模型网关调用失败";
    }

    private String truncate(String text, int maxLen) {
        if (text == null) {
            return null;
        }
        return text.length() > maxLen ? text.substring(0, maxLen) : text;
    }

    public record GatewayProbeResult(
            boolean success,
            int latencyMs,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            String responsePreview,
            String errorMessage
    ) {}
}
