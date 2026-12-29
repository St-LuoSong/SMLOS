package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.agent.AgentMemoryService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 长期学习者记忆透明管理接口（TASK-028 / REQ-014 / ADR-022）。
 */
@RestController
@RequestMapping("/api/v1/agent/memories")
public class AgentMemoryController {

    private final AgentMemoryService memoryService;

    public AgentMemoryController(AgentMemoryService memoryService) {
        this.memoryService = memoryService;
    }

    @GetMapping
    public ApiResponse<List<AgentDtos.MemoryResponse>> listMemories(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Boolean enabledOnly
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(memoryService.listMemories(currentUser, category, enabledOnly));
    }

    @PostMapping
    public ApiResponse<AgentDtos.MemoryResponse> upsertMemory(
            @Valid @RequestBody AgentDtos.UpsertMemoryRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(memoryService.upsertMemory(currentUser, request, null));
    }

    @PatchMapping("/{memoryId}")
    public ApiResponse<AgentDtos.MemoryResponse> updateMemory(
            @PathVariable Long memoryId,
            @Valid @RequestBody AgentDtos.UpsertMemoryRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(memoryService.updateMemory(currentUser, memoryId, request));
    }

    @DeleteMapping("/{memoryId}")
    public ApiResponse<Map<String, Object>> deleteMemory(@PathVariable Long memoryId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        memoryService.deleteMemory(currentUser, memoryId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(memoryId)));
    }
}
