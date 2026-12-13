package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;

import java.time.LocalDateTime;

@TableName("kb_node")
public class KbNode {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long kbId;
    private Long parentId;
    private String nodeType;
    private String assetOrigin;
    private String docFormat;
    private Long createdBy;
    private String title;
    private String summary;
    private String contentMarkdown;
    private String contentJson;
    private String sourceAnchorsJson;
    private Integer isUserEdited;
    private Integer sourceFileRemoved;
    private Integer sortOrder;
    @Version
    private Integer version;
    private Long lastModifiedBy;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static KbNode newRichText(Long creatorId) {
        return newNative(creatorId, "RICH_TEXT");
    }

    public static KbNode newNative(Long creatorId, String docFormat) {
        KbNode node = new KbNode();
        node.assetOrigin = "NATIVE";
        node.docFormat = (docFormat != null && !docFormat.isBlank()) ? docFormat : "RICH_TEXT";
        node.createdBy = creatorId;
        node.isUserEdited = 1;
        return node;
    }

    public String getAssetOrigin() { return assetOrigin; }
    public void setAssetOrigin(String assetOrigin) { this.assetOrigin = assetOrigin; }
    public String getDocFormat() { return docFormat; }
    public void setDocFormat(String docFormat) { this.docFormat = docFormat; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }

    public boolean isNativeDocument() {
        return "NATIVE".equals(assetOrigin);
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getKbId() {
        return kbId;
    }

    public void setKbId(Long kbId) {
        this.kbId = kbId;
    }

    public Long getParentId() {
        return parentId;
    }

    public void setParentId(Long parentId) {
        this.parentId = parentId;
    }

    public String getNodeType() {
        return nodeType;
    }

    public void setNodeType(String nodeType) {
        this.nodeType = nodeType;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public String getContentMarkdown() {
        return contentMarkdown;
    }

    public void setContentMarkdown(String contentMarkdown) {
        this.contentMarkdown = contentMarkdown;
    }

    public String getContentJson() {
        return contentJson;
    }

    public void setContentJson(String contentJson) {
        this.contentJson = contentJson;
    }

    public String getSourceAnchorsJson() {
        return sourceAnchorsJson;
    }

    public void setSourceAnchorsJson(String sourceAnchorsJson) {
        this.sourceAnchorsJson = sourceAnchorsJson;
    }

    public Integer getIsUserEdited() {
        return isUserEdited;
    }

    public void setIsUserEdited(Integer isUserEdited) {
        this.isUserEdited = isUserEdited;
    }

    public Integer getSourceFileRemoved() {
        return sourceFileRemoved;
    }

    public void setSourceFileRemoved(Integer sourceFileRemoved) {
        this.sourceFileRemoved = sourceFileRemoved;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public Long getLastModifiedBy() {
        return lastModifiedBy;
    }

    public void setLastModifiedBy(Long lastModifiedBy) {
        this.lastModifiedBy = lastModifiedBy;
    }

    public Integer getDeleted() {
        return deleted;
    }

    public void setDeleted(Integer deleted) {
        this.deleted = deleted;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
