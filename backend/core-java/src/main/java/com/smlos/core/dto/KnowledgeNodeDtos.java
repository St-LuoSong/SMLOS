package com.smlos.core.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class KnowledgeNodeDtos {

    private KnowledgeNodeDtos() {
    }

    public record CreateNodeRequest(
            Long parentId,
            String nodeType,
            @NotBlank(message = "节点标题不能为空")
            @Size(max = 240, message = "节点标题不能超过 240 个字符")
            String title,
            @Size(max = 2000, message = "节点摘要不能超过 2000 个字符")
            String summary,
            String contentMarkdown,
            String docFormat,
            Long templateId,
            Object contentJson
    ) {
        public CreateNodeRequest(
                Long parentId,
                String nodeType,
                String title,
                String summary,
                String contentMarkdown
        ) {
            this(parentId, nodeType, title, summary, contentMarkdown, "RICH_TEXT", null, null);
        }
    }

    public record UpdateNodeRequest(
            @Size(max = 240, message = "节点标题不能超过 240 个字符")
            String title,
            String nodeType,
            @Size(max = 2000, message = "节点摘要不能超过 2000 个字符")
            String summary,
            String contentMarkdown,
            Integer expectedVersion
    ) {}

    public record ReorderNodeRequest(
            @NotNull(message = "待移动节点 ID 不能为空")
            Long nodeId,
            Long targetParentId,
            Integer targetIndex
    ) {}

    public record MergeNodesRequest(
            @NotEmpty(message = "至少选择两个节点进行合并")
            List<Long> nodeIds,
            @Size(max = 240, message = "合并后标题不能超过 240 个字符")
            String targetTitle,
            String targetNodeType
    ) {}

    public record SplitSectionInput(
            @NotBlank(message = "拆分后的子标题不能为空")
            @Size(max = 240, message = "子标题不能超过 240 个字符")
            String title,
            String summary,
            String contentMarkdown
    ) {}

    public record SplitNodeRequest(
            String mode,
            List<SplitSectionInput> sections
    ) {}

    public record ReorganizeNodeRequest(
            String instruction,
            Boolean suggestChildren,
            Boolean applyImmediately,
            Long providerId
    ) {}

    public record SuggestedChildDto(
            String title,
            String summary,
            String contentMarkdown
    ) {}

    public record ReorganizeNodeResponse(
            KnowledgeBaseDtos.KbNodeResponse node,
            String mode,
            List<String> keywords,
            List<SuggestedChildDto> suggestedChildren,
            List<KnowledgeBaseDtos.KbNodeResponse> createdChildren
    ) {}

    public record DeleteNodeResult(
            String nodeId,
            int deletedCount,
            int promotedChildrenCount
    ) {}
}
