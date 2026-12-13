package com.smlos.core.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

public final class SourceAnnotationDtos {

    private SourceAnnotationDtos() {
    }

    public record CreateAnnotationRequest(
            @Min(value = 1, message = "页码必须大于等于 1")
            @Max(value = 100000, message = "页码超出范围")
            Integer pageNo,

            @Size(max = 128, message = "位置标签不能超过 128 字")
            String locationLabel,

            @Size(max = 16, message = "批注类型不合法")
            String annotationType,

            @Size(max = 24, message = "颜色标识不合法")
            String color,

            @Size(max = 4000, message = "划词摘录不能超过 4000 字")
            String quoteText,

            @Size(max = 8000, message = "批注内容不能超过 8000 字")
            String noteContent,

            JsonNode anchor,

            @Size(max = 16, message = "可见性标识不合法")
            String visibility
    ) {}

    public record UpdateAnnotationRequest(
            @Size(max = 24, message = "颜色标识不合法")
            String color,

            @Size(max = 8000, message = "批注内容不能超过 8000 字")
            String noteContent,

            @Size(max = 16, message = "可见性标识不合法")
            String visibility
    ) {}

    public record AnnotationResponse(
            String id,
            String kbId,
            String fileId,
            String userId,
            String authorName,
            int pageNo,
            String locationLabel,
            String annotationType,
            String color,
            String quoteText,
            String noteContent,
            JsonNode anchor,
            String visibility,
            boolean canEdit,
            boolean canDelete,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record VisionCropExplainRequest(
            @Min(value = 1, message = "页码必须大于等于 1")
            @Max(value = 100000, message = "页码超出范围")
            Integer pageNo,

            @Size(max = 128, message = "位置标签不能超过 128 字")
            String locationLabel,

            @NotBlank(message = "框选截图数据不能为空")
            String imageDataUrl,

            @Size(max = 2000, message = "补充问题不能超过 2000 字")
            String prompt,

            Long providerId
    ) {}

    public record VisionCropExplainResponse(
            String explanationMarkdown,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokens
    ) {}
}
