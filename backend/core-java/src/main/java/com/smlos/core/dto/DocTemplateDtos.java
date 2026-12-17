package com.smlos.core.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

public final class DocTemplateDtos {

    private DocTemplateDtos() {
    }

    public record CreateUserTemplateRequest(
            @NotBlank(message = "模板名称不能为空")
            @Size(max = 128, message = "模板名称不能超过 128 个字符")
            String name,
            @NotBlank(message = "文档类型不能为空")
            String docFormat,
            @Size(max = 64, message = "分类不能超过 64 个字符")
            String category,
            @Size(max = 500, message = "简介不能超过 500 个字符")
            String description,
            @Size(max = 32)
            String coverIcon,
            Object contentJson,
            String contentMarkdown
    ) {}

    public record DocTemplateItemDto(
            String id,
            String scope,
            String ownerUserId,
            String docFormat,
            String category,
            String name,
            String description,
            String coverIcon,
            String previewSnippet,
            int sortOrder,
            boolean canDelete,
            LocalDateTime updatedAt
    ) {}

    public record DocTemplateDetailDto(
            String id,
            String scope,
            String ownerUserId,
            String docFormat,
            String category,
            String name,
            String description,
            String coverIcon,
            Object contentJson,
            String contentMarkdown,
            int sortOrder,
            boolean canDelete,
            LocalDateTime updatedAt
    ) {}
}
