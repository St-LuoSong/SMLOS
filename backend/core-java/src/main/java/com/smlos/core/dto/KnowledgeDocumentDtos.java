package com.smlos.core.dto;

import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class KnowledgeDocumentDtos {

    private KnowledgeDocumentDtos() {
    }

    public record ActiveEditorDto(
            String userId,
            String displayName,
            String lastActiveAt,
            boolean self
    ) {}

    public record NodeDocumentResponse(
            String id,
            String kbId,
            String parentId,
            String nodeType,
            String title,
            String summary,
            String contentMarkdown,
            Object contentJson,
            List<KnowledgeBaseDtos.SourceAnchorDto> sourceAnchors,
            boolean userEdited,
            boolean sourceFileRemoved,
            int version,
            String lastModifiedBy,
            String lastModifiedByName,
            LocalDateTime updatedAt,
            int versionCount,
            List<ActiveEditorDto> activeEditors,
            Integer indexedChunks,
            String vectorSyncStatus,
            String docFormat,
            String createdBy
    ) {
        public NodeDocumentResponse(
                String id,
                String kbId,
                String parentId,
                String nodeType,
                String title,
                String summary,
                String contentMarkdown,
                Object contentJson,
                List<KnowledgeBaseDtos.SourceAnchorDto> sourceAnchors,
                boolean userEdited,
                boolean sourceFileRemoved,
                int version,
                String lastModifiedBy,
                String lastModifiedByName,
                LocalDateTime updatedAt,
                int versionCount,
                List<ActiveEditorDto> activeEditors,
                Integer indexedChunks,
                String vectorSyncStatus
        ) {
            this(
                    id, kbId, parentId, nodeType, title, summary, contentMarkdown, contentJson,
                    sourceAnchors, userEdited, sourceFileRemoved, version, lastModifiedBy,
                    lastModifiedByName, updatedAt, versionCount, activeEditors, indexedChunks,
                    vectorSyncStatus, "RICH_TEXT", null
            );
        }
    }

    public record SaveNodeDocumentRequest(
            @Size(max = 240, message = "文档标题不能超过 240 个字符")
            String title,
            @Size(max = 2000, message = "摘要不能超过 2000 个字符")
            String summary,
            String contentMarkdown,
            Object contentJson,
            @Size(max = 240, message = "变更说明不能超过 240 个字符")
            String changeSummary,
            Integer expectedVersion,
            Boolean forceOverwrite
    ) {}

    public record VersionConflictSnapshot(
            int latestVersion,
            String title,
            String summary,
            String contentMarkdown,
            Object contentJson,
            String lastModifiedByName,
            LocalDateTime updatedAt
    ) {}

    public record NodeVersionItemDto(
            String id,
            String nodeId,
            int versionNo,
            String title,
            String summary,
            String contentMarkdown,
            Object contentJson,
            String changeSummary,
            String editorUserId,
            String editorDisplayName,
            LocalDateTime createdAt
    ) {}

    public record RestoreVersionRequest(
            Integer expectedVersion,
            @Size(max = 240, message = "回滚说明不能超过 240 个字符")
            String changeSummary
    ) {}

    public record KbImageUploadResponse(
            String imageId,
            String imageKey,
            String url,
            String filename,
            String mimeType,
            long sizeBytes
    ) {}
}
