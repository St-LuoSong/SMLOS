package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("exam_template")
public class ExamTemplate {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String scope;
    private Long ownerUserId;
    private String name;
    private String subjectTag;
    private String examType;
    private String description;
    private Integer durationMinutes;
    private BigDecimal totalScore;
    private String headerConfigJson;
    private String sectionsJson;
    private String formattingJson;
    private String sourceFilename;
    private String sourceFileExt;
    private String sourceMinioBucket;
    private String sourceMinioKey;
    private Integer usageCount;
    private Integer sortOrder;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }

    public Long getOwnerUserId() { return ownerUserId; }
    public void setOwnerUserId(Long ownerUserId) { this.ownerUserId = ownerUserId; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getSubjectTag() { return subjectTag; }
    public void setSubjectTag(String subjectTag) { this.subjectTag = subjectTag; }

    public String getExamType() { return examType; }
    public void setExamType(String examType) { this.examType = examType; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public Integer getDurationMinutes() { return durationMinutes; }
    public void setDurationMinutes(Integer durationMinutes) { this.durationMinutes = durationMinutes; }

    public BigDecimal getTotalScore() { return totalScore; }
    public void setTotalScore(BigDecimal totalScore) { this.totalScore = totalScore; }

    public String getHeaderConfigJson() { return headerConfigJson; }
    public void setHeaderConfigJson(String headerConfigJson) { this.headerConfigJson = headerConfigJson; }

    public String getSectionsJson() { return sectionsJson; }
    public void setSectionsJson(String sectionsJson) { this.sectionsJson = sectionsJson; }

    public String getFormattingJson() { return formattingJson; }
    public void setFormattingJson(String formattingJson) { this.formattingJson = formattingJson; }

    public String getSourceFilename() { return sourceFilename; }
    public void setSourceFilename(String sourceFilename) { this.sourceFilename = sourceFilename; }

    public String getSourceFileExt() { return sourceFileExt; }
    public void setSourceFileExt(String sourceFileExt) { this.sourceFileExt = sourceFileExt; }

    public String getSourceMinioBucket() { return sourceMinioBucket; }
    public void setSourceMinioBucket(String sourceMinioBucket) { this.sourceMinioBucket = sourceMinioBucket; }

    public String getSourceMinioKey() { return sourceMinioKey; }
    public void setSourceMinioKey(String sourceMinioKey) { this.sourceMinioKey = sourceMinioKey; }

    public Integer getUsageCount() { return usageCount; }
    public void setUsageCount(Integer usageCount) { this.usageCount = usageCount; }

    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }

    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
