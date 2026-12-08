package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.entity.SysSetting;
import com.smlos.core.mapper.SysSettingMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class HealthController {

    private final SmlosProperties properties;
    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectProvider<SysSettingMapper> sysSettingMapperProvider;
    private final RestClient probeClient;

    public HealthController(
            SmlosProperties properties,
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<SysSettingMapper> sysSettingMapperProvider
    ) {
        this.properties = properties;
        this.jdbcTemplateProvider = jdbcTemplateProvider;
        this.redisTemplateProvider = redisTemplateProvider;
        this.sysSettingMapperProvider = sysSettingMapperProvider;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(2));
        this.probeClient = RestClient.builder().requestFactory(factory).build();
    }

    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        Map<String, Object> dependencies = new LinkedHashMap<>();
        dependencies.put("mysql", probeMysql());
        dependencies.put("valkey", probeValkey());
        dependencies.put("minio", probeHttp(properties.minio().endpoint() + "/minio/health/live"));
        dependencies.put("aiPython", probeHttp(properties.aiPython().baseUrl() + "/health"));
        dependencies.put("litellm", probeHttp(properties.litellm().baseUrl() + "/health/liveliness"));

        boolean coreUp = isUp(dependencies.get("mysql"))
                && isUp(dependencies.get("valkey"))
                && isUp(dependencies.get("minio"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("service", "smlos-core-java");
        payload.put("status", coreUp ? "UP" : "DEGRADED");
        payload.put("dependencies", dependencies);
        return ApiResponse.ok(payload);
    }

    @GetMapping("/v1/system/meta")
    public ApiResponse<Map<String, Object>> systemMeta() {
        String brandName = properties.brand() != null && properties.brand().name() != null
                ? properties.brand().name()
                : "SMLOS 智学助手";
        String registrationMode = querySetting("registration_mode", "OPEN");
        String dbBrand = querySetting("brand_name", brandName);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("brandName", dbBrand);
        payload.put("registrationMode", registrationMode);
        payload.put("defaultTheme", "system");
        payload.put("version", "0.1.0-M1");
        return ApiResponse.ok(payload);
    }

    private Map<String, Object> probeMysql() {
        JdbcTemplate jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        if (jdbcTemplate == null) {
            return Map.of("status", "UNKNOWN", "detail", "JdbcTemplate unavailable");
        }
        try {
            Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return Map.of("status", Integer.valueOf(1).equals(result) ? "UP" : "DOWN");
        } catch (Exception ex) {
            return Map.of("status", "DOWN", "detail", ex.getClass().getSimpleName());
        }
    }

    private Map<String, Object> probeValkey() {
        StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
        if (redisTemplate == null || redisTemplate.getConnectionFactory() == null) {
            return Map.of("status", "UNKNOWN", "detail", "RedisTemplate unavailable");
        }
        try (var connection = redisTemplate.getConnectionFactory().getConnection()) {
            String pong = connection.ping();
            return Map.of("status", "PONG".equalsIgnoreCase(pong) ? "UP" : "DOWN");
        } catch (Exception ex) {
            return Map.of("status", "DOWN", "detail", ex.getClass().getSimpleName());
        }
    }

    private Map<String, Object> probeHttp(String url) {
        try {
            var response = probeClient.get().uri(url).retrieve().toBodilessEntity();
            return Map.of("status", response.getStatusCode().is2xxSuccessful() ? "UP" : "DOWN", "url", url);
        } catch (Exception ex) {
            return Map.of("status", "DOWN", "url", url, "detail", ex.getClass().getSimpleName());
        }
    }

    private String querySetting(String key, String fallback) {
        SysSettingMapper mapper = sysSettingMapperProvider.getIfAvailable();
        if (mapper == null) {
            return fallback;
        }
        try {
            SysSetting setting = mapper.selectById(key);
            if (setting != null && setting.getSettingValue() != null && !setting.getSettingValue().isBlank()) {
                return setting.getSettingValue();
            }
            return fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private boolean isUp(Object dep) {
        if (dep instanceof Map<?, ?> map) {
            return "UP".equals(map.get("status"));
        }
        return false;
    }
}
