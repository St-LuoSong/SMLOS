package com.smlos.core.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class ChatDtos {

    private ChatDtos() {
    }

    public record CreateSessionRequest(
            @Size(max = 200, message = "会话标题不能超过 200 字")
            String title,
            String contextType,
            String kbId,
            String kbNodeId,
            String providerId,
            String reasoningEffort,
            Boolean strictKbMode
    ) {}

    public record UpdateSessionRequest(
            @Size(max = 200, message = "会话标题不能超过 200 字")
            String title,
            Boolean archived,
            String kbId,
            Boolean clearKb,
            String kbNodeId,
            Boolean clearKbNode,
            String providerId,
            Boolean clearProvider,
            String reasoningEffort,
            Boolean strictKbMode
    ) {}

    public record SendMessageRequest(
            @NotBlank(message = "提问内容不能为空")
            @Size(max = 24000, message = "单次提问不能超过 24000 字")
            String content,
            String providerId,
            String reasoningEffort,
            Boolean strictKbMode,
            Integer topK
    ) {}

    public record CitationDto(
            int index,
            String fileId,
            String filename,
            Integer pageNo,
            String locationLabel,
            String sectionTitle,
            double score,
            String snippet
    ) {}

    public record TokenUsageDto(
            int promptTokens,
            int completionTokens,
            int totalTokens
    ) {}

    public record SessionResponse(
            String id,
            String userId,
            String title,
            String contextType,
            String kbId,
            String kbName,
            String kbNodeId,
            String kbNodeTitle,
            String providerId,
            String modelName,
            String reasoningEffort,
            boolean strictKbMode,
            boolean archived,
            long messageCount,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record MessageResponse(
            String id,
            String sessionId,
            String role,
            String content,
            List<CitationDto> citations,
            boolean fallbackGeneralUsed,
            TokenUsageDto tokenUsage,
            LocalDateTime createdAt
    ) {}
}
