package com.smlos.core.service;

import com.smlos.core.common.BusinessException;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class SourcePreviewService {
    private static final Logger log = LoggerFactory.getLogger(SourcePreviewService.class);
    private final KnowledgeBaseService knowledgeBases;
    private final KbSourceFileMapper files;
    private final MinioStorageService storage;
    private final AiPythonClient python;
    private final boolean officeEnabled;

    public SourcePreviewService(KnowledgeBaseService knowledgeBases, KbSourceFileMapper files,
                                MinioStorageService storage, AiPythonClient python,
                                @Value("${SMLOS_OFFICE_PREVIEW_ENABLED:false}") boolean officeEnabled) {
        this.knowledgeBases = knowledgeBases;
        this.files = files;
        this.storage = storage;
        this.python = python;
        this.officeEnabled = officeEnabled;
    }

    public record Preview(String mediaType, InputStream stream) {}

    public record PreviewRange(
            int status,
            String mediaType,
            String etag,
            long totalLength,
            long rangeStart,
            long rangeEnd,
            long contentLength,
            InputStream stream
    ) {}

    public record Conversion(String bucket, String sourceKey, String previewKey, String extension, String sha256) {}

    /**
     * 支持 HTTP 206 Range 按页分片流式预览与 ETag 304 私有协商缓存，显著降低低带宽下大体积 PDF 首屏等待时间。
     */
    public Optional<PreviewRange> openRange(
            AuthenticatedUser user,
            Long kbId,
            Long fileId,
            String rangeHeader,
            String ifNoneMatch
    ) {
        knowledgeBases.requireReadableKb(user, kbId);
        KbSourceFile file = files.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }
        String mediaType = resolvePreviewMediaType(file.getFileExt());
        String bucket = file.getMinioBucket();
        String objectKey;
        long totalLength;
        String etag;

        if (mediaType != null) {
            objectKey = file.getMinioObjectKey();
            totalLength = (file.getFileSizeBytes() != null && file.getFileSizeBytes() > 0)
                    ? file.getFileSizeBytes()
                    : storage.statObjectLength(bucket, objectKey);
            etag = buildEtag(file.getContentSha256(), file.getId(), "raw");
        } else {
            if ("READY".equals(file.getPreviewStatus())) {
                String cachedKey = key(file);
                long cachedSize = storage.statCachedPreviewLength(bucket, cachedKey);
                if (cachedSize > 0) {
                    mediaType = "application/pdf";
                    objectKey = cachedKey;
                    totalLength = cachedSize;
                    etag = buildEtag(file.getPreviewAttempt(), file.getId(), "preview");
                } else {
                    if (!officeEnabled) {
                        throw unavailable("Office 预览转换未开启");
                    }
                    enqueue(file);
                    return Optional.empty();
                }
            } else {
                if (!officeEnabled) {
                    throw unavailable("Office 预览转换未开启");
                }
                enqueue(file);
                return Optional.empty();
            }
        }

        // 无 Range 头且命中 ETag 强校验时返回 304 Not Modified，零流量秒开
        if ((rangeHeader == null || rangeHeader.isBlank()) && etagMatches(ifNoneMatch, etag)) {
            return Optional.of(new PreviewRange(304, mediaType, etag, totalLength, 0, -1, 0, null));
        }

        if (rangeHeader != null && !rangeHeader.isBlank() && totalLength > 0) {
            long[] parsed = parseSingleByteRange(rangeHeader, totalLength);
            if (parsed == null) {
                return Optional.of(new PreviewRange(416, mediaType, etag, totalLength, 0, -1, 0, null));
            }
            long start = parsed[0];
            long end = parsed[1];
            long partLen = end - start + 1;
            InputStream partStream = storage.downloadRangeStream(bucket, objectKey, start, partLen);
            return Optional.of(new PreviewRange(206, mediaType, etag, totalLength, start, end, partLen, partStream));
        }

        InputStream fullStream = storage.downloadStream(bucket, objectKey);
        return Optional.of(new PreviewRange(200, mediaType, etag, totalLength, 0, Math.max(0, totalLength - 1), totalLength, fullStream));
    }

    private static String resolvePreviewMediaType(String ext) {
        String safe = ext != null ? ext.trim().toLowerCase(java.util.Locale.ROOT) : "";
        return switch (safe) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "txt", "md", "csv" -> "text/plain;charset=UTF-8";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "docx", "pptx" -> null;
            default -> throw new BusinessException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, 41501, "该格式请下载原件查看");
        };
    }

    private static String buildEtag(String fingerprint, Long fileId, String kind) {
        String token = (fingerprint != null && !fingerprint.isBlank())
                ? fingerprint.trim()
                : (kind + "-" + fileId);
        return "\"smlos-" + kind + "-" + token + "\"";
    }

    private static boolean etagMatches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank() || etag == null) {
            return false;
        }
        for (String candidate : ifNoneMatch.split(",")) {
            String trimmed = candidate.trim();
            if ("*".equals(trimmed) || etag.equals(trimmed) || ("W/" + etag).equals(trimmed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 按 RFC 9110 解析单段 Byte Range（bytes=start-end / bytes=start- / bytes=-suffix）。
     * 非法或越界返回 null（触发 HTTP 416）。
     */
    static long[] parseSingleByteRange(String rangeHeader, long totalLength) {
        if (rangeHeader == null || totalLength <= 0) {
            return null;
        }
        String trimmed = rangeHeader.trim();
        if (!trimmed.toLowerCase(java.util.Locale.ROOT).startsWith("bytes=")) {
            return null;
        }
        String spec = trimmed.substring(6).trim();
        // 仅支持单段 Range（pdf.js 标准请求均为单段 Range）
        if (spec.isEmpty() || spec.contains(",")) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (startPart.isEmpty()) {
                // suffix-byte-range-spec: bytes=-N
                long suffix = Long.parseLong(endPart);
                if (suffix <= 0) return null;
                start = Math.max(0L, totalLength - suffix);
                end = totalLength - 1;
            } else {
                start = Long.parseLong(startPart);
                if (start < 0 || start >= totalLength) return null;
                if (endPart.isEmpty()) {
                    end = totalLength - 1;
                } else {
                    end = Long.parseLong(endPart);
                    if (end < start) return null;
                    end = Math.min(end, totalLength - 1);
                }
            }
            return new long[]{start, end};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** An empty result means the caller can poll again, or download the original immediately. */
    public Optional<Preview> open(AuthenticatedUser user, Long kbId, Long fileId) {
        knowledgeBases.requireReadableKb(user, kbId);
        KbSourceFile file = files.selectById(fileId);
        if (file == null || !kbId.equals(file.getKbId())) {
            throw BusinessException.notFound(40421, "未找到该原始资料文件");
        }
        // Uploaded Content-Type is untrusted. Never serve active content inline.
        String mediaType = switch (file.getFileExt()) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "txt", "md", "csv" -> "text/plain;charset=UTF-8";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "docx", "pptx" -> null;
            default -> throw new BusinessException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, 41501, "该格式请下载原件查看");
        };
        if (mediaType != null) {
            return Optional.of(new Preview(mediaType,
                    storage.downloadStream(file.getMinioBucket(), file.getMinioObjectKey())));
        }
        if ("READY".equals(file.getPreviewStatus())) {
            InputStream cached = storage.openCachedPreview(file.getMinioBucket(), key(file));
            if (cached != null) {
                return Optional.of(new Preview("application/pdf", cached));
            }
        }
        if (!officeEnabled) {
            throw unavailable("Office 预览转换未开启");
        }
        enqueue(file);
        return Optional.empty();
    }

    private void enqueue(KbSourceFile file) {
        String attempt = UUID.randomUUID().toString();
        if (files.enqueuePreview(file, attempt) == 0) {
            if ("FAILED".equals(file.getPreviewStatus()) && files.isPreviewFailureCoolingDown(file.getId())) {
                throw unavailable("预览生成失败，请稍后重试");
            }
            return;
        }
        try {
            python.postInternalJson("/internal/v1/tasks/preview",
                    Map.of("file_id", file.getId().toString(), "attempt", attempt), Duration.ofSeconds(5));
        } catch (RuntimeException ex) {
            log.warn("Preview enqueue failed for file {}", file.getId(), ex);
            if (files.transitionPreview(file.getId(), attempt, "QUEUED", "FAILED") == 1) {
                throw unavailable("预览队列暂不可用");
            }
        }
    }

    @Transactional
    public Optional<Conversion> claim(Long fileId, UUID attempt) {
        if (!officeEnabled || files.transitionPreview(fileId, attempt.toString(), "QUEUED", "RUNNING") == 0) {
            return Optional.empty();
        }
        KbSourceFile file = files.selectById(fileId);
        if (file == null || !fileId.equals(file.getId())) {
            return Optional.empty();
        }
        return Optional.of(new Conversion(file.getMinioBucket(), file.getMinioObjectKey(), key(file),
                file.getFileExt(), file.getContentSha256()));
    }

    public boolean finish(Long fileId, UUID attempt, boolean success) {
        String target = success ? "READY" : "FAILED";
        if (files.transitionPreview(fileId, attempt.toString(), "RUNNING", target) == 1) {
            return true;
        }
        // A lost acknowledgment can replay the same callback. Preserve its published PDF.
        KbSourceFile file = files.selectById(fileId);
        return file != null && attempt.toString().equals(file.getPreviewAttempt())
                && target.equals(file.getPreviewStatus());
    }

    static String prefix(KbSourceFile file) {
        return "kb-previews/" + file.getKbId() + "/" + file.getId() + "/";
    }

    private static String key(KbSourceFile file) {
        return prefix(file) + file.getPreviewAttempt() + "/preview.pdf";
    }

    private static BusinessException unavailable(String detail) {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, 50318, detail + "，可下载原件查看");
    }
}
