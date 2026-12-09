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

    public record Stage2TriggerRequest(
            Integer pageStart,
            Integer pageEnd,
            String customInstruction
    ) {}

    public record VisionProviderOptionDto(
            String id,
            String name,
            String modelName,
            String scope
    ) {}

    public record VisionEnhanceEstimateResponse(
            String kbId,
            String fileId,
            String filename,
            int totalPages,
            int complexPageCount,
            int formulaPageCount,
            int scannedPageCount,
            int targetPageCount,
            List<Integer> targetPages,
            int estimatedInputTokens,
            int estimatedOutputTokens,
            int estimatedTotalTokens,
            int estimatedSeconds,
            boolean hasVisionProvider,
            String selectedProviderId,
            String selectedProviderName,
            String modelName,
            String matchedPricingLabel,
            boolean priceMatched,
            Double inputPricePer1mCny,
            Double outputPricePer1mCny,
            Double estimatedCostCny,
            Double estimatedCostUsd,
            String pricingNote,
            boolean visionEnhanced,
            List<VisionProviderOptionDto> availableProviders
    ) {}

    public record VisionEnhanceTriggerRequest(
            Integer pageStart,
            Integer pageEnd,
            Boolean onlyComplex,
            Long providerId,
            String customInstruction
    ) {}

    public record OutlineNodePayload(
            String title,
            String summary,
            @JsonProperty("page_no") Integer pageNo,
            @JsonProperty("location_label") String locationLabel
    ) {}

    public record DeepenedNodePayload(
            String title,
            @JsonProperty("node_type") String nodeType,
            String summary,
            @JsonProperty("content_markdown") String contentMarkdown,
            List<String> keywords,
            List<Map<String, Object>> relations,
            @JsonProperty("page_no") Integer pageNo,
            @JsonProperty("location_label") String locationLabel,
            List<DeepenedNodePayload> children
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
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("file_stage2_status") String fileStage2Status,
            @JsonProperty("deepened_tree") List<DeepenedNodePayload> deepenedTree,
            @JsonProperty("token_usage") Map<String, Object> tokenUsage
    ) {
        public TaskCallbackRequest(
                String idempotencyKey,
                String fileId,
                String status,
                String fileStage1Status,
                String stageLabel,
                Integer progressPercent,
                Integer pageCount,
                Map<String, Object> result,
                List<OutlineNodePayload> outlineNodes,
                String errorMessage
        ) {
            this(
                    idempotencyKey,
                    fileId,
                    status,
                    fileStage1Status,
                    stageLabel,
                    progressPercent,
                    pageCount,
                    result,
                    outlineNodes,
                    errorMessage,
                    null,
                    null,
                    null
            );
        }
    }
}
