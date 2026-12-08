package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.AuthDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public ApiResponse<AuthDtos.AuthTokenResponse> register(
            @Valid @RequestBody AuthDtos.RegisterRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.register(
                request,
                extractDeviceInfo(httpRequest),
                extractClientIp(httpRequest)
        ));
    }

    @PostMapping("/login")
    public ApiResponse<AuthDtos.AuthTokenResponse> login(
            @Valid @RequestBody AuthDtos.LoginRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.login(
                request,
                extractDeviceInfo(httpRequest),
                extractClientIp(httpRequest)
        ));
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthDtos.AuthTokenResponse> refresh(
            @Valid @RequestBody AuthDtos.RefreshTokenRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.refresh(
                request,
                extractDeviceInfo(httpRequest),
                extractClientIp(httpRequest)
        ));
    }

    @PostMapping("/logout")
    public ApiResponse<Map<String, Object>> logout() {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        authService.logout(currentUser);
        return ApiResponse.ok(Map.of("loggedOut", true));
    }

    private String extractDeviceInfo(HttpServletRequest request) {
        String ua = request.getHeader(HttpHeaders.USER_AGENT);
        if (ua == null || ua.isBlank()) {
            return "Unknown Device";
        }
        String trimmed = ua.trim();
        return trimmed.length() > 255 ? trimmed.substring(0, 255) : trimmed;
    }

    private String extractClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first.length() > 64 ? first.substring(0, 64) : first;
            }
        }
        String remote = request.getRemoteAddr();
        return remote != null && remote.length() > 64 ? remote.substring(0, 64) : remote;
    }
}
