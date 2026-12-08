package com.smlos.core.service;

import com.smlos.core.config.InternalTokenFilter;
import com.smlos.core.config.SmlosProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class AiPythonClient {

    private static final Logger log = LoggerFactory.getLogger(AiPythonClient.class);

    private final SmlosProperties properties;
    private final RestClient restClient;

    public AiPythonClient(SmlosProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.restClient = RestClient.builder().requestFactory(factory).build();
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
