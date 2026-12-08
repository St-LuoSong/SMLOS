package com.smlos.core.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public final class TaskDtos {

    private TaskDtos() {
    }

    public record TaskResponse(
            String id,
            String taskUuid,
            String kbId,
            String kbName,
            String fileId,
            String filename,
            String taskType,
            String status,
            String stageLabel,
            int progressPercent,
            Map<String, Object> result,
            String errorMessage,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record OutlineNodePayload(
            String title,
            String summary,
            @JsonProperty("page_no") Integer pageNo,
            @JsonProperty("location_label") String locationLabel
    ) {}

    public record TaskCallbackRequest(
            @JsonProperty("idempotency_key") String idempotencyKey,
            @JsonProperty("file_id") String fileId,
            String status,
            @JsonProperty("file_stage1_status") String fileStage1Status,
            @JsonProperty("stage_label") String stageLabel,
            @JsonProperty("progress_percent") Integer progressPercent,
            @JsonProperty("page_count") Integer pageCount,
            Map<String, Object> result,
            @JsonProperty("outline_nodes") List<OutlineNodePayload> outlineNodes,
            @JsonProperty("error_message") String errorMessage
    ) {}
}
