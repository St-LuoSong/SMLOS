package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.UserDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.UserProfileService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/user")
public class UserProfileController {

    private final UserProfileService userProfileService;

    public UserProfileController(UserProfileService userProfileService) {
        this.userProfileService = userProfileService;
    }

    @GetMapping("/me")
    public ApiResponse<UserDtos.UserProfileResponse> me() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(userProfileService.getCurrentProfile(currentUser.userId()));
    }

    @PutMapping("/profile")
    public ApiResponse<UserDtos.UserProfileResponse> updateProfile(
            @Valid @RequestBody UserDtos.UpdateProfileRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(userProfileService.updateProfile(currentUser.userId(), request));
    }

    @PutMapping("/preferences")
    public ApiResponse<UserDtos.UserProfileResponse> updatePreferences(
            @Valid @RequestBody UserDtos.UpdatePreferencesRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(userProfileService.updatePreferences(currentUser.userId(), request));
    }

    @PutMapping("/password")
    public ApiResponse<Map<String, Object>> changePassword(
            @Valid @RequestBody UserDtos.ChangePasswordRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        int revokedOtherSessions = userProfileService.changePassword(currentUser, request);
        return ApiResponse.ok(Map.of(
                "passwordUpdated", true,
                "revokedOtherSessions", revokedOtherSessions
        ));
    }

    @GetMapping("/sessions")
    public ApiResponse<List<UserDtos.UserSessionResponse>> listSessions() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(userProfileService.listSessions(currentUser));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ApiResponse<Map<String, Object>> revokeSession(@PathVariable Long sessionId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        userProfileService.revokeSession(currentUser, sessionId);
        return ApiResponse.ok(Map.of("revoked", true, "sessionId", String.valueOf(sessionId)));
    }

    @DeleteMapping("/account")
    public ApiResponse<Map<String, Object>> deleteAccount(
            @Valid @RequestBody UserDtos.DeleteAccountRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        userProfileService.deleteAccount(currentUser, request);
        return ApiResponse.ok(Map.of("deleted", true));
    }
}
