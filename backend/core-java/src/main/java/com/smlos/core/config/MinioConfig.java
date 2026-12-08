package com.smlos.core.config;

import io.minio.MinioClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MinioConfig {

    @Bean
    public MinioClient minioClient(SmlosProperties properties) {
        SmlosProperties.Minio minio = properties.minio();
        String endpoint = (minio != null && minio.endpoint() != null && !minio.endpoint().isBlank())
                ? minio.endpoint()
                : "http://localhost:9000";
        String accessKey = (minio != null && minio.accessKey() != null) ? minio.accessKey() : "smlosadmin";
        String secretKey = (minio != null && minio.secretKey() != null) ? minio.secretKey() : "smlos_minio_dev_2026";
        return MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();
    }
}
