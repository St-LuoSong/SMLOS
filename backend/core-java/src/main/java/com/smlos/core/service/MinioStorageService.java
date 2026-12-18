package com.smlos.core.service;

import com.smlos.core.common.BusinessException;
import com.smlos.core.config.SmlosProperties;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Item;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

@Service
public class MinioStorageService {

    private static final Logger log = LoggerFactory.getLogger(MinioStorageService.class);

    private final MinioClient minioClient;
    private final SmlosProperties properties;

    public MinioStorageService(MinioClient minioClient, SmlosProperties properties) {
        this.minioClient = minioClient;
        this.properties = properties;
    }

    public String getRawBucket() {
        if (properties.minio() != null && properties.minio().bucketRaw() != null && !properties.minio().bucketRaw().isBlank()) {
            return properties.minio().bucketRaw();
        }
        return "smlos-raw-files";
    }

    public String getExportsBucket() {
        if (properties.minio() != null && properties.minio().bucketExports() != null && !properties.minio().bucketExports().isBlank()) {
            return properties.minio().bucketExports();
        }
        return "smlos-exports";
    }

    public void uploadBytes(String bucket, String objectKey, byte[] content, String contentType) {
        try {
            ensureBucketExists(bucket);
            try (InputStream is = new ByteArrayInputStream(content)) {
                minioClient.putObject(
                        PutObjectArgs.builder()
                                .bucket(bucket)
                                .object(objectKey)
                                .stream(is, content.length, -1)
                                .contentType(contentType != null && !contentType.isBlank()
                                        ? contentType
                                        : "application/octet-stream")
                                .build()
                );
            }
        } catch (Exception ex) {
            log.error("MinIO upload failed for bucket={} key={}", bucket, objectKey, ex);
            throw new BusinessException(HttpStatus.BAD_GATEWAY, 50201, "原始文件写入对象存储失败，请确认 MinIO 服务正常");
        }
    }

    /** Only a missing cached object warrants reconversion. Never enqueue on a storage outage. */
    public InputStream openCachedPreview(String bucket, String key) {
        try {
            return minioClient.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (ErrorResponseException ex) {
            if ("NoSuchKey".equals(ex.errorResponse().code())) {
                return null;
            }
            log.warn("Preview storage rejected read for {}", key, ex);
        } catch (Exception ex) {
            log.warn("Preview storage unavailable for {}", key, ex);
        }
        throw BusinessException.internalError("预览存储暂不可用，请稍后重试");
    }

    /** 查询对象总字节数（用于 HTTP 206 Range 预览分片计算）。 */
    public long statObjectLength(String bucket, String objectKey) {
        try {
            StatObjectResponse stat = minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(bucket)
                            .object(objectKey)
                            .build()
            );
            return stat != null ? stat.size() : -1L;
        } catch (Exception ex) {
            log.error("MinIO stat failed for bucket={} key={}", bucket, objectKey, ex);
            throw BusinessException.notFound(40420, "对象存储中未找到该原始文件");
        }
    }

    /** 查询缓存预览 PDF 总字节数；对象不存在返回 -1。 */
    public long statCachedPreviewLength(String bucket, String key) {
        try {
            StatObjectResponse stat = minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(bucket)
                            .object(key)
                            .build()
            );
            return stat != null ? stat.size() : -1L;
        } catch (ErrorResponseException ex) {
            if ("NoSuchKey".equals(ex.errorResponse().code())) {
                return -1L;
            }
            log.warn("Preview storage rejected stat for {}", key, ex);
        } catch (Exception ex) {
            log.warn("Preview storage unavailable for stat {}", key, ex);
        }
        throw BusinessException.internalError("预览存储暂不可用，请稍后重试");
    }

    /** 按字节范围（offset + length）从 MinIO 精确读取分片流，供 pdf.js HTTP 206 Range 流式预览使用。 */
    public InputStream downloadRangeStream(String bucket, String objectKey, long offset, long length) {
        try {
            return minioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(bucket)
                            .object(objectKey)
                            .offset(offset)
                            .length(length)
                            .build()
            );
        } catch (Exception ex) {
            log.error("MinIO range download failed for bucket={} key={} offset={} len={}",
                    bucket, objectKey, offset, length, ex);
            throw BusinessException.notFound(40420, "对象存储中未找到该原始文件");
        }
    }

    public InputStream downloadStream(String bucket, String objectKey) {
        try {
            return minioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(bucket)
                            .object(objectKey)
                            .build()
            );
        } catch (Exception ex) {
            log.error("MinIO download failed for bucket={} key={}", bucket, objectKey, ex);
            throw BusinessException.notFound(40420, "对象存储中未找到该原始文件");
        }
    }

    public void removeObjectQuietly(String bucket, String objectKey) {
        try {
            minioClient.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(bucket)
                            .object(objectKey)
                            .build()
            );
        } catch (Exception ex) {
            log.warn("Failed to remove MinIO object bucket={} key={}: {}", bucket, objectKey, ex.getMessage());
        }
    }

    public int removeObjectsByPrefixQuietly(String bucket, String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return 0;
        }
        int removed = 0;
        try {
            Iterable<Result<Item>> results = minioClient.listObjects(
                    ListObjectsArgs.builder()
                            .bucket(bucket)
                            .prefix(prefix)
                            .recursive(true)
                            .build()
            );
            for (Result<Item> result : results) {
                Item item = result.get();
                if (item != null && item.objectName() != null && !item.isDir()) {
                    removeObjectQuietly(bucket, item.objectName());
                    removed++;
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to clean MinIO prefix bucket={} prefix={}: {}", bucket, prefix, ex.getMessage());
        }
        return removed;
    }

    private void ensureBucketExists(String bucket) throws Exception {
        boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
        if (!exists) {
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
    }
}
