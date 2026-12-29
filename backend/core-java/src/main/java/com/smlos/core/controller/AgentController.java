package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.agent.AgentRunService;
import com.smlos.core.service.agent.AgentToolRegistry;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * V3 端云协同 AI Agent 运行时与任务控制接口（TASK-028 / REQ-013 / ADR-021）。
 */
@RestController
@RequestMapping("/api/v1/agent")
public class AgentController {

    private final AgentRunService agentRunService;
    private final AgentToolRegistry toolRegistry;

    public AgentController(AgentRunService agentRunService, AgentToolRegistry toolRegistry) {
        this.agentRunService = agentRunService;
        this.toolRegistry = toolRegistry;
    }

    @GetMapping("/tools")
    public ApiResponse<List<AgentDtos.ToolDescriptorDto>> listTools() {
        SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(toolRegistry.listBuiltInTools());
    }

    @GetMapping("/runs")
    public ApiResponse<List<AgentDtos.RunSummaryResponse>> listRuns(
            @RequestParam(required = false) Long sessionId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "20") int limit
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(agentRunService.listRuns(currentUser, sessionId, status, limit));
    }

    @GetMapping("/runs/{runId}")
    public ApiResponse<AgentDtos.RunDetailResponse> getRunDetail(@PathVariable Long runId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(agentRunService.getRunDetail(currentUser, runId));
    }

    @PostMapping(value = "/runs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter createAndStreamRun(@Valid @RequestBody AgentDtos.CreateRunRequest request) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return agentRunService.createAndStreamRun(currentUser, request);
    }

    @PostMapping(value = "/runs/{runId}/resume/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter resumeRun(
            @PathVariable Long runId,
            @Valid @RequestBody AgentDtos.ResumeRunRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return agentRunService.resumeAndStreamRun(currentUser, runId, request);
    }

    @PostMapping(value = "/runs/{runId}/rerun/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter rerun(@PathVariable Long runId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return agentRunService.rerunAndStream(currentUser, runId);
    }

    @PostMapping("/runs/{runId}/pause")
    public ApiResponse<AgentDtos.RunDetailResponse> pauseRun(@PathVariable Long runId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(agentRunService.pauseRun(currentUser, runId));
    }

    @PostMapping("/runs/{runId}/cancel")
    public ApiResponse<AgentDtos.RunDetailResponse> cancelRun(@PathVariable Long runId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(agentRunService.cancelRun(currentUser, runId));
    }
}
