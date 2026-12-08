package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.ProviderDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.AiProviderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/providers")
public class AiProviderController {

    private final AiProviderService providerService;

    public AiProviderController(AiProviderService providerService) {
        this.providerService = providerService;
    }

    @GetMapping
    public ApiResponse<List<ProviderDtos.ProviderResponse>> listProviders(
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String capability
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.listVisibleProviders(currentUser, scope, capability));
    }

    @PostMapping
    public ApiResponse<ProviderDtos.ProviderResponse> createProvider(
            @Valid @RequestBody ProviderDtos.CreateProviderRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.createProvider(currentUser, request));
    }

    @PutMapping("/{id}")
    public ApiResponse<ProviderDtos.ProviderResponse> updateProvider(
            @PathVariable Long id,
            @Valid @RequestBody ProviderDtos.UpdateProviderRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.updateProvider(currentUser, id, request));
    }

    @PatchMapping("/{id}/toggle")
    public ApiResponse<ProviderDtos.ProviderResponse> toggleProvider(@PathVariable Long id) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.toggleProvider(currentUser, id));
    }

    @PatchMapping("/{id}/default")
    public ApiResponse<ProviderDtos.ProviderResponse> setDefaultProvider(@PathVariable Long id) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.setDefaultProvider(currentUser, id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> deleteProvider(@PathVariable Long id) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        providerService.deleteProvider(currentUser, id);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(id)));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<ProviderDtos.ProviderTestResponse> testConnection(@PathVariable Long id) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.testProviderConnection(currentUser, id));
    }

    @GetMapping("/quota-summary")
    public ApiResponse<ProviderDtos.QuotaSummaryResponse> quotaSummary() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.getQuotaSummary(currentUser));
    }

    @GetMapping("/logs")
    public ApiResponse<List<ProviderDtos.CallLogResponse>> callLogs(
            @RequestParam(required = false) String scope,
            @RequestParam(defaultValue = "false") boolean allUsers,
            @RequestParam(defaultValue = "50") int limit
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(providerService.listCallLogs(currentUser, scope, allUsers, limit));
    }
}
