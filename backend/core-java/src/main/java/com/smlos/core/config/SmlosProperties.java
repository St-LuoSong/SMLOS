package com.smlos.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "smlos")
public record SmlosProperties(
        Brand brand,
        Cors cors,
        Auth auth,
        AiPython aiPython,
        Litellm litellm,
        Crypto crypto,
        Minio minio
) {
    public record Brand(String name) {}

    public record Cors(List<String> allowedOrigins) {}

    public record Auth(
            String jwtSecret,
            long accessTokenExpirationMinutes,
            long refreshTokenExpirationDays,
            BootstrapAdmin bootstrapAdmin
    ) {
        public record BootstrapAdmin(
                boolean enabled,
                String username,
                String password,
                String nickname,
                String email
        ) {}
    }

    public record AiPython(String baseUrl, String internalToken) {}

    public record Litellm(String baseUrl, String masterKey) {}

    public record Crypto(String providerAesKey) {}

    public record Minio(
            String endpoint,
            String accessKey,
            String secretKey,
            String bucketRaw,
            String bucketExports,
            String bucketTemp
    ) {}
}
