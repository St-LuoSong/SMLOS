package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("kb_file_change_request")
public class KbFileChangeRequest {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long groupId;
    private Long kbId;
    private String requestType;
    private Long targetFileId;
    private String originalFilename;
    private String fileExt;
    private String mimeType;
    private Long fileSizeBytes;
    private String contentSha256;
    private String stagingBucket;
    private String stagingObjectKey;
    private Integer autoStage2;
    private Integer deleteUneditedNodes;
    private Long requesterUserId;
    private String reason;
    private String status;
    private Long reviewerUserId;
    private String reviewComment;
    private LocalDateTime reviewedAt;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getGroupId() { return groupId; }
    public void setGroupId(Long groupId) { this.groupId = groupId; }

    public Long getKbId() { return kbId; }
    public void setKbId(Long kbId) { this.kbId = kbId; }

    public String getRequestType() { return requestType; }
    public void setRequestType(String requestType) { this.requestType = requestType; }

    public Long getTargetFileId() { return targetFileId; }
    public void setTargetFileId(Long targetFileId) { this.targetFileId = targetFileId; }

    public String getOriginalFilename() { return originalFilename; }
    public void setOriginalFilename(String originalFilename) { this.originalFilename = originalFilename; }

    public String getFileExt() { return fileExt; }
    public void setFileExt(String fileExt) { this.fileExt = fileExt; }

    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }

    public Long getFileSizeBytes() { return fileSizeBytes; }
    public void setFileSizeBytes(Long fileSizeBytes) { this.fileSizeBytes = fileSizeBytes; }

    public String getContentSha256() { return contentSha256; }
    public void setContentSha256(String contentSha256) { this.contentSha256 = contentSha256; }

    public String getStagingBucket() { return stagingBucket; }
    public void setStagingBucket(String stagingBucket) { this.stagingBucket = stagingBucket; }

    public String getStagingObjectKey() { return stagingObjectKey; }
    public void setStagingObjectKey(String stagingObjectKey) { this.stagingObjectKey = stagingObjectKey; }

    public Integer getAutoStage2() { return autoStage2; }
    public void setAutoStage2(Integer autoStage2) { this.autoStage2 = autoStage2; }

    public Integer getDeleteUneditedNodes() { return deleteUneditedNodes; }
    public void setDeleteUneditedNodes(Integer deleteUneditedNodes) { this.deleteUneditedNodes = deleteUneditedNodes; }

    public Long getRequesterUserId() { return requesterUserId; }
    public void setRequesterUserId(Long requesterUserId) { this.requesterUserId = requesterUserId; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Long getReviewerUserId() { return reviewerUserId; }
    public void setReviewerUserId(Long reviewerUserId) { this.reviewerUserId = reviewerUserId; }

    public String getReviewComment() { return reviewComment; }
    public void setReviewComment(String reviewComment) { this.reviewComment = reviewComment; }

    public LocalDateTime getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(LocalDateTime reviewedAt) { this.reviewedAt = reviewedAt; }

    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
