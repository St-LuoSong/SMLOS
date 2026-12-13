package com.smlos.core.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

public final class WorkgroupFileRequestDtos {

    private WorkgroupFileRequestDtos() {
    }

    public record SubmitDeleteFileRequest(
            @NotNull(message = "请选择目标知识库")
            Long kbId,
            @NotNull(message = "请选择要申请删除的原件")
            Long fileId,
            @Size(max = 500, message = "申请理由不能超过 500 个字符")
            String reason,
            Boolean deleteUneditedNodes
    ) {}

    public record ReviewDecisionRequest(
            @Size(max = 500, message = "审批意见不能超过 500 个字符")
            String comment
    ) {}

    public record FileChangeRequestItemDto(
            String id,
            String groupId,
            String kbId,
            String kbName,
            String requestType,
            String targetFileId,
            String originalFilename,
            String fileExt,
            String mimeType,
            long fileSizeBytes,
            String contentSha256,
            boolean autoStage2,
            boolean deleteUneditedNodes,
            String requesterUserId,
            String requesterName,
            String reason,
            String status,
            String reviewerUserId,
            String reviewerName,
            String reviewComment,
            LocalDateTime reviewedAt,
            LocalDateTime createdAt,
            boolean canApprove,
            boolean canWithdraw,
            boolean canPreview
    ) {}
}
