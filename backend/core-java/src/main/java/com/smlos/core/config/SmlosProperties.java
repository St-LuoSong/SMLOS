package com.smlos.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "smlos")
public record SmlosProperties(
        Brand brand,
        Cors cors,
        AiPython aiPython,
        Litellm litellm,
        Minio minio
) {
    public record Brand(String name) {}

    public record Cors(List<String> allowedOrigins) {}

    public record AiPython(String baseUrl, String internalToken) {}

    public record Litellm(String baseUrl, String masterKey) {}

    public record Minio(
            String endpoint,
            String accessKey,
            String secretKey,
            String bucketRaw,
            String bucketExports,
            String bucketTemp
    ) {}
}
