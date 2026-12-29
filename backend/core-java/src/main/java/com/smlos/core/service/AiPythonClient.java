package com.smlos.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.config.InternalTokenFilter;
import com.smlos.core.config.SmlosProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

@Service
public class AiPythonClient {

    private static final Logger log = LoggerFactory.getLogger(AiPythonClient.class);

    private final SmlosProperties properties;
    private final RestClient restClient;
    private final HttpClient streamingHttpClient;
    private final ObjectMapper objectMapper;

    public AiPythonClient(SmlosProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.streamingHttpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public void dispatchStage1Task(Map<String, Object> payload) {
        String url = baseUrl() + "/internal/v1/tasks/stage1";
        restClient.post()
                .uri(url)
                .header(InternalTokenFilter.HEADER_NAME, internalToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    public void dispatchStage2Task(Map<String, Object> payload) {
        String url = baseUrl() + "/internal/v1/tasks/stage2";
        restClient.post()
                .uri(url)
                .header(InternalTokenFilter.HEADER_NAME, internalToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    public JsonNode reorganizeNode(Map<String, Object> payload) {
        return postInternalJson("/internal/v1/knowledge/reorganize-node", payload, Duration.ofSeconds(90));
    }

    public JsonNode generatePptxOutline(Map<String, Object> payload) {
        return postInternalJson("/internal/v1/export/pptx-outline", payload, Duration.ofSeconds(90));
    }

    public void dispatchDocExportTask(Map<String, Object> payload) {
        String url = baseUrl() + "/internal/v1/tasks/export";
        restClient.post()
                .uri(url)
                .header(InternalTokenFilter.HEADER_NAME, internalToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    public JsonNode estimateVisionEnhance(Map<String, Object> payload) {
        return postInternalJson("/internal/v1/parse/vision-estimate", payload, Duration.ofSeconds(15));
    }

    public void dispatchVisionEnhanceTask(Map<String, Object> payload) {
        String url = baseUrl() + "/internal/v1/tasks/vision-enhance";
        restClient.post()
                .uri(url)
                .header(InternalTokenFilter.HEADER_NAME, internalToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    public void deleteVectorsByFileQuietly(Long kbId, Long fileId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("kb_id", String.valueOf(kbId));
            body.put("file_id", String.valueOf(fileId));
            restClient.post()
                    .uri(baseUrl() + "/internal/v1/vectors/delete")
                    .header(InternalTokenFilter.HEADER_NAME, internalToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Failed to delete Qdrant vectors for kbId={} fileId={}: {}", kbId, fileId, ex.getMessage());
        }
    }

    public void deleteVectorsByKbQuietly(Long kbId) {
        try {
            Map<String, Object> body = Map.of("kb_id", String.valueOf(kbId));
            restClient.post()
                    .uri(baseUrl() + "/internal/v1/vectors/delete")
                    .header(InternalTokenFilter.HEADER_NAME, internalToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Failed to delete Qdrant vectors for kbId={}: {}", kbId, ex.getMessage());
        }
    }

    public void deleteVectorsByNodeQuietly(Long kbId, Long nodeId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("kb_id", String.valueOf(kbId));
            body.put("node_id", String.valueOf(nodeId));
            restClient.post()
                    .uri(baseUrl() + "/internal/v1/vectors/delete")
                    .header(InternalTokenFilter.HEADER_NAME, internalToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Failed to delete Qdrant vectors for kbId={} nodeId={}: {}", kbId, nodeId, ex.getMessage());
        }
    }

    /**
     * 将在线编辑/回滚后的知识节点（kb_node）做增量分块向量化并写入 Qdrant，确保 RAG 问答实时命中最新内容。
     */
    public JsonNode upsertNodeVectors(Map<String, Object> payload) {
        return postInternalJson("/internal/v1/vectors/upsert-node", payload, Duration.ofSeconds(30));
    }

    /**
     * 拉取指定原件在 Qdrant 中已入库的全部切片（用于 300+ 页大文档连续阅读，不限分页截断）。
     */
    public JsonNode fetchFileChunks(Long kbId, Long fileId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("kb_id", String.valueOf(kbId));
        body.put("file_id", String.valueOf(fileId));
        return postInternalJson("/internal/v1/vectors/file-chunks", body, Duration.ofSeconds(30));
    }

    /**
     * 调用 ai-python 内部向量混合检索接口（供 Agent 域内检索工具复用，先由 Java 强校验 KB 读权限）。
     */
    public JsonNode searchKbVectors(
            Long kbId,
            String query,
            int topK,
            Map<String, Object> embeddingProvider
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("kb_id", String.valueOf(kbId));
        body.put("query", query);
        body.put("top_k", Math.max(1, Math.min(topK, 12)));
        if (embeddingProvider != null && !embeddingProvider.isEmpty()) {
            body.put("embedding_provider", embeddingProvider);
        }
        return postInternalJson("/internal/v1/vectors/search", body, Duration.ofSeconds(30));
    }

    /**
     * 调用 ai-python 内部流式 RAG 问答接口并逐条解析 SSE 事件回调，保持零缓冲透传。
     */
    public void streamRagChat(
            Map<String, Object> payload,
            BiConsumer<String, String> onSseEvent,
            BooleanSupplier isCancelled
    ) throws IOException, InterruptedException {
        streamInternalSse("/internal/v1/rag/chat/stream", payload, Duration.ofSeconds(210), onSseEvent, isCancelled);
    }

    /**
     * 调用 ai-python 内部无状态 Agent 单步推理 SSE 接口（TASK-028/029，支持原生 tools 与 JSON ReAct 降级）。
     */
    public void streamAgentStep(
            Map<String, Object> payload,
            BiConsumer<String, String> onSseEvent,
            BooleanSupplier isCancelled
    ) throws IOException, InterruptedException {
        streamInternalSse("/internal/v1/agent/step/stream", payload, Duration.ofSeconds(210), onSseEvent, isCancelled);
    }

    private void streamInternalSse(
            String path,
            Map<String, Object> payload,
            Duration timeout,
            BiConsumer<String, String> onSseEvent,
            BooleanSupplier isCancelled
    ) throws IOException, InterruptedException {
        String jsonBody = objectMapper.writeValueAsString(payload);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .timeout(timeout)
                .header(InternalTokenFilter.HEADER_NAME, internalToken())
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();

        HttpResponse<InputStream> response = streamingHttpClient.send(
                request,
                HttpResponse.BodyHandlers.ofInputStream()
        );
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String errBody;
            try (InputStream in = response.body()) {
                errBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            throw new IOException("ai-python SSE " + path + " HTTP " + response.statusCode() + ": " + errBody);
        }

        try (InputStream in = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String currentEvent = "message";
            StringBuilder dataBuf = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (isCancelled.getAsBoolean()) {
                    break;
                }
                if (line.isEmpty()) {
                    if (!dataBuf.isEmpty()) {
                        onSseEvent.accept(currentEvent, dataBuf.toString());
                        dataBuf.setLength(0);
                    }
                    currentEvent = "message";
                    continue;
                }
                if (line.startsWith(":")) {
                    continue;
                }
                if (line.startsWith("event:")) {
                    currentEvent = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    if (!dataBuf.isEmpty()) {
                        dataBuf.append('\n');
                    }
                    dataBuf.append(line.substring(5).trim());
                }
            }
            if (!dataBuf.isEmpty() && !isCancelled.getAsBoolean()) {
                onSseEvent.accept(currentEvent, dataBuf.toString());
            }
        }
    }

    /**
     * 调用 ai-python 内部结构化 AI 出题或单题重生成接口（HTTP/1.1，长超时）。
     */
    public JsonNode postInternalJson(String path, Map<String, Object> payload, Duration timeout) {
        try {
            String jsonBody = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl() + path))
                    .timeout(timeout)
                    .header(InternalTokenFilter.HEADER_NAME, internalToken())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = streamingHttpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return objectMapper.readTree(response.body());
            }
            String detail = extractPythonError(response.body(), response.statusCode());
            if (response.statusCode() == 400) {
                throw BusinessException.badRequest(40070, detail);
            }
            throw BusinessException.internalError("AI 出题服务调用失败：" + detail);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw BusinessException.internalError("AI 出题服务调用异常：" + ex.getMessage());
        }
    }

    private String extractPythonError(String body, int status) {
        try {
            JsonNode node = objectMapper.readTree(body);
            if (node.has("detail")) {
                return node.get("detail").asText();
            }
        } catch (Exception ignored) {
            // ignore
        }
        return "HTTP " + status + (body != null && !body.isBlank() ? ": " + body.substring(0, Math.min(body.length(), 240)) : "");
    }

    private String baseUrl() {
        if (properties.aiPython() != null && properties.aiPython().baseUrl() != null) {
            return properties.aiPython().baseUrl().replaceAll("/+$", "");
        }
        return "http://localhost:8000";
    }

    private String internalToken() {
        return properties.aiPython() != null && properties.aiPython().internalToken() != null
                ? properties.aiPython().internalToken()
                : "";
    }
}
