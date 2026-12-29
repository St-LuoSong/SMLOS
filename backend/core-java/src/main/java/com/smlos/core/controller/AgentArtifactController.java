package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.AgentDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.agent.AgentArtifactService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 工作成果中心索引接口（TASK-028 / REQ-013 / ADR-024）。
 */
@RestController
@RequestMapping("/api/v1/agent/artifacts")
public class AgentArtifactController {

    private final AgentArtifactService artifactService;

    public AgentArtifactController(AgentArtifactService artifactService) {
        this.artifactService = artifactService;
    }

    @GetMapping
    public ApiResponse<List<AgentDtos.ArtifactResponse>> listArtifacts(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Long runId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "40") int limit
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(artifactService.listArtifacts(currentUser, type, runId, keyword, limit));
    }

    @PatchMapping("/{artifactId}")
    public ApiResponse<AgentDtos.ArtifactResponse> updateArtifact(
            @PathVariable Long artifactId,
            @Valid @RequestBody AgentDtos.UpdateArtifactRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(artifactService.updateArtifact(currentUser, artifactId, request));
    }

    @DeleteMapping("/{artifactId}")
    public ApiResponse<Map<String, Object>> deleteArtifact(@PathVariable Long artifactId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        artifactService.deleteArtifact(currentUser, artifactId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(artifactId)));
    }
}
