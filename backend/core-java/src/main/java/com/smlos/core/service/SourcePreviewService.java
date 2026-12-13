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
    public record Conversion(String bucket, String sourceKey, String previewKey, String extension, String sha256) {}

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
