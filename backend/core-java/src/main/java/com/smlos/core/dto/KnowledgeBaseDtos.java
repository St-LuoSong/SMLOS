package com.smlos.core.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class KnowledgeBaseDtos {

    private KnowledgeBaseDtos() {
    }

    public record CreateKbRequest(
            @NotBlank(message = "知识库名称不能为空")
            @Size(min = 1, max = 128, message = "知识库名称不能超过 128 字")
            String name,

            @Size(max = 1000, message = "简介不能超过 1000 字")
            String description,

            @Size(max = 64, message = "课程分类不能超过 64 字")
            String category,

            @Size(max = 12, message = "最多添加 12 个标签")
            List<@NotBlank @Size(max = 32) String> tags
    ) {}

    public record UpdateKbRequest(
            @NotBlank(message = "知识库名称不能为空")
            @Size(min = 1, max = 128, message = "知识库名称不能超过 128 字")
            String name,

            @Size(max = 1000, message = "简介不能超过 1000 字")
            String description,

            @Size(max = 64, message = "课程分类不能超过 64 字")
            String category,

            @Size(max = 12, message = "最多添加 12 个标签")
            List<@NotBlank @Size(max = 32) String> tags
    ) {}

    public record KbResponse(
            String id,
            String ownerUserId,
            String name,
            String description,
            String category,
            List<String> tags,
            boolean archived,
            int sharedGroupCount,
            long fileCount,
            long nodeCount,
            long totalSizeBytes,
            String lastModifiedBy,
            String lastModifiedByName,
            LocalDateTime lastModifiedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String accessRole,
            boolean canEdit,
            boolean canManage,
            boolean canDelete,
            boolean canRequestFileChange,
            String approvalGroupId
    ) {
        public KbResponse(
                String id,
                String ownerUserId,
                String name,
                String description,
                String category,
                List<String> tags,
                boolean archived,
                int sharedGroupCount,
                long fileCount,
                long nodeCount,
                long totalSizeBytes,
                String lastModifiedBy,
                String lastModifiedByName,
                LocalDateTime lastModifiedAt,
                LocalDateTime createdAt,
                LocalDateTime updatedAt,
                String accessRole,
                boolean canEdit,
                boolean canManage,
                boolean canDelete
        ) {
            this(
                    id, ownerUserId, name, description, category, tags, archived,
                    sharedGroupCount, fileCount, nodeCount, totalSizeBytes,
                    lastModifiedBy, lastModifiedByName, lastModifiedAt, createdAt, updatedAt,
                    accessRole, canEdit, canManage, canDelete, false, null
            );
        }

        public KbResponse(
                String id,
                String ownerUserId,
                String name,
                String description,
                String category,
                List<String> tags,
                boolean archived,
                int sharedGroupCount,
                long fileCount,
                long nodeCount,
                long totalSizeBytes,
                String lastModifiedBy,
                String lastModifiedByName,
                LocalDateTime lastModifiedAt,
                LocalDateTime createdAt,
                LocalDateTime updatedAt
        ) {
            this(
                    id,
                    ownerUserId,
                    name,
                    description,
                    category,
                    tags,
                    archived,
                    sharedGroupCount,
                    fileCount,
                    nodeCount,
                    totalSizeBytes,
                    lastModifiedBy,
                    lastModifiedByName,
                    lastModifiedAt,
                    createdAt,
                    updatedAt,
                    "OWNER",
                    true,
                    true,
                    true,
                    false,
                    null
            );
        }
    }

    public record KbSourceFileResponse(
            String id,
            String kbId,
            String uploaderUserId,
            String originalFilename,
            String fileExt,
            String mimeType,
            long fileSizeBytes,
            String contentSha256,
            Integer pageCount,
            String stage1Status,
            String stage2Status,
            String previewStatus,
            String previewAttempt,
            String parseError,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            int complexPageCount,
            int formulaPageCount,
            int scannedPageCount,
            boolean visionEnhanced
    ) {
        public KbSourceFileResponse(
                String id,
                String kbId,
                String uploaderUserId,
                String originalFilename,
                String fileExt,
                String mimeType,
                long fileSizeBytes,
                String contentSha256,
                Integer pageCount,
                String stage1Status,
                String stage2Status,
                String parseError,
                LocalDateTime createdAt,
                LocalDateTime updatedAt
        ) {
            this(
                    id,
                    kbId,
                    uploaderUserId,
                    originalFilename,
                    fileExt,
                    mimeType,
                    fileSizeBytes,
                    contentSha256,
                    pageCount,
                    stage1Status,
                    stage2Status,
                null,
                null,
                    parseError,
                    createdAt,
                    updatedAt,
                    0,
                    0,
                    0,
                    false
            );
        }
    }

    public record UploadFailureItem(
            String filename,
            int code,
            String reason
    ) {}

    public record BatchUploadResponse(
            List<KbSourceFileResponse> uploaded,
            List<UploadFailureItem> skipped
    ) {}

    public record FileDeleteResult(
            String fileId,
            int deletedUneditedNodes,
            int preservedMarkedNodes
    ) {}

    public record SourceAnchorDto(
            String fileId,
            String filename,
            Integer pageNo,
            String locationLabel
    ) {}

    public record KbNodeResponse(
            String id,
            String kbId,
            String parentId,
            String nodeType,
            String title,
            String summary,
            String contentMarkdown,
            List<SourceAnchorDto> sourceAnchors,
            boolean userEdited,
            boolean sourceFileRemoved,
            int sortOrder,
            int version,
            LocalDateTime updatedAt,
            String assetOrigin,
            String docFormat,
            String createdBy,
            List<KbNodeResponse> children
    ) {}

    public record KbOutlineResponse(
            String kbId,
            int totalNodes,
            List<KbNodeResponse> tree
    ) {}

    public record FileChunkItemDto(
            String chunkId,
            int chunkIndex,
            Integer pageNo,
            String locationLabel,
            String sectionTitle,
            String text
    ) {}

    public record FileChunksResponse(
            String kbId,
            String fileId,
            String filename,
            int totalChunks,
            List<FileChunkItemDto> chunks
    ) {}
}
