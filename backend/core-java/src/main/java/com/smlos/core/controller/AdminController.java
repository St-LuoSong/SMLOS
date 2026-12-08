package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.AdminDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.AdminService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    @GetMapping("/settings")
    public ApiResponse<AdminDtos.AdminSettingsResponse> getSettings() {
        return ApiResponse.ok(adminService.getSettings());
    }

    @PutMapping("/settings")
    public ApiResponse<AdminDtos.AdminSettingsResponse> updateSettings(
            @Valid @RequestBody AdminDtos.UpdateAdminSettingsRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(adminService.updateSettings(currentUser.userId(), request));
    }

    @GetMapping("/invite-codes")
    public ApiResponse<List<AdminDtos.InviteCodeResponse>> listInviteCodes() {
        return ApiResponse.ok(adminService.listInviteCodes());
    }

    @PostMapping("/invite-codes")
    public ApiResponse<AdminDtos.InviteCodeResponse> createInviteCode(
            @Valid @RequestBody AdminDtos.CreateInviteCodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(adminService.createInviteCode(currentUser.userId(), request));
    }

    @PatchMapping("/invite-codes/{id}/toggle")
    public ApiResponse<AdminDtos.InviteCodeResponse> toggleInviteCode(@PathVariable Long id) {
        return ApiResponse.ok(adminService.toggleInviteCode(id));
    }
}
