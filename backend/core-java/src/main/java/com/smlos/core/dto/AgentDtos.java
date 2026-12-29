package com.smlos.core.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * V3 端云协同 AI Agent 控制面 DTO（TASK-028 / REQ-013 / REQ-014 / ADR-021~024）。
 */
public final class AgentDtos {

    private AgentDtos() {
    }

    public record ClientToolSchemaDto(
            @NotBlank @Size(max = 128) String name,
            @Size(max = 500) String description,
            String tier,
            String target,
            Map<String, Object> parameters
    ) {}

    public record ActiveSkillDto(
            @NotBlank @Size(max = 80) String id,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 400) String description,
            @Size(max = 8000) String instructions,
            List<@Size(max = 80) String> allowedTools,
            @Size(max = 32) String source
    ) {}

    public record CreateRunRequest(
            String sessionId,
            String kbId,
            String providerId,
            @Size(max = 32) String mode,
            @NotBlank(message = "任务目标不能为空")
            @Size(max = 24000, message = "任务目标不能超过 24000 字")
            String goalText,
            @Min(1) @Max(12) Integer maxSteps,
            List<ClientToolSchemaDto> clientTools,
            String screenshotBase64,
            ActiveSkillDto activeSkill
    ) {
        public CreateRunRequest(
                String sessionId,
                String kbId,
                String providerId,
                String mode,
                String goalText,
                Integer maxSteps,
                List<ClientToolSchemaDto> clientTools,
                String screenshotBase64
        ) {
            this(sessionId, kbId, providerId, mode, goalText, maxSteps, clientTools, screenshotBase64, null);
        }
    }

    public record ResumeRunRequest(
            @NotBlank(message = "恢复动作不能为空")
            String action,
            String ticketId,
            String permissionScope,
            Map<String, Object> editedArgs,
            @Size(max = 500) String comment,
            String clientToolCallId,
            Object clientToolOutput,
            Boolean clientToolSuccess,
            @Size(max = 1000) String clientToolError
    ) {}

    public record ToolDescriptorDto(
            String name,
            String displayName,
            String description,
            String tier,
            String target,
            boolean requiresApproval,
            Map<String, Object> parameters
    ) {}

    public record PlanItemDto(
            int index,
            String title,
            String status
    ) {}

    public record StepResponse(
            String id,
            String runId,
            int stepNo,
            String stepType,
            String toolName,
            String toolTier,
            String toolTarget,
            String toolCallId,
            String title,
            String thoughtSummary,
            Object input,
            String outputSummary,
            Object artifactRef,
            String status,
            String errorMessage,
            long latencyMs,
            int promptTokens,
            int completionTokens,
            LocalDateTime createdAt
    ) {}

    public record ApprovalTicketResponse(
            String id,
            String runId,
            String stepId,
            String toolCallId,
            String toolName,
            String operationSummary,
            String targetResource,
            String impactSummary,
            Object proposedArgs,
            Object editedArgs,
            String permissionScope,
            String decision,
            String decisionComment,
            LocalDateTime decidedAt,
            LocalDateTime createdAt
    ) {}

    public record PendingClientToolDto(
            String toolCallId,
            String toolName,
            String target,
            Object arguments,
            String stepId
    ) {}

    public record ArtifactResponse(
            String id,
            String runId,
            String runTitle,
            String stepId,
            String kbId,
            String artifactType,
            String title,
            String targetEntityType,
            String targetEntityId,
            String targetRoute,
            String summary,
            String fileFormat,
            long sizeBytes,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record UpdateArtifactRequest(
            @NotBlank(message = "成果名称不能为空")
            @Size(max = 240, message = "成果名称不能超过 240 字")
            String title,
            @Size(max = 1000, message = "摘要不能超过 1000 字")
            String summary
    ) {}

    public record RunSummaryResponse(
            String id,
            String sessionId,
            String kbId,
            String mode,
            String title,
            String goalText,
            String status,
            boolean pauseRequested,
            String modelName,
            String protocolMode,
            int stepCount,
            int maxSteps,
            int totalPromptTokens,
            int totalCompletionTokens,
            int tokensSavedByCompaction,
            double estimatedCostUsd,
            long totalLatencyMs,
            int artifactCount,
            boolean hasPendingApproval,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record RunDetailResponse(
            String id,
            String sessionId,
            String kbId,
            String mode,
            String title,
            String goalText,
            String status,
            boolean pauseRequested,
            String modelName,
            String protocolMode,
            List<PlanItemDto> plan,
            int stepCount,
            int maxSteps,
            int lastStableStepNo,
            int compactionCount,
            int tokensSavedByCompaction,
            int totalPromptTokens,
            int totalCompletionTokens,
            double estimatedCostUsd,
            long totalLatencyMs,
            String finalAnswerMessageId,
            String finalAnswerText,
            Object citations,
            String errorMessage,
            List<String> trustedTools,
            List<String> alwaysAskTools,
            ApprovalTicketResponse pendingApproval,
            PendingClientToolDto pendingClientTool,
            List<StepResponse> steps,
            List<ArtifactResponse> artifacts,
            boolean canResumeFromFailed,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record MemoryResponse(
            String id,
            String category,
            String subjectTag,
            String memoryKey,
            String content,
            double confidence,
            String sourceRunId,
            boolean enabled,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record UpsertMemoryRequest(
            @NotBlank(message = "记忆分类不能为空")
            String category,
            @Size(max = 64) String subjectTag,
            @Size(max = 128) String memoryKey,
            @NotBlank(message = "记忆内容不能为空")
            @Size(max = 1000, message = "记忆内容不能超过 1000 字")
            String content,
            @DecimalMin("0.1") @DecimalMax("1.0") Double confidence,
            Boolean enabled
    ) {}
}
