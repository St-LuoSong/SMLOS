package com.smlos.core.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank(message = "用户名不能为空")
            @Size(min = 3, max = 32, message = "用户名长度须在 3 到 32 位之间")
            @Pattern(regexp = "^[a-zA-Z0-9_.-]+$", message = "用户名仅允许字母、数字、下划线、点或连字符")
            String username,

            @NotBlank(message = "密码不能为空")
            @Size(min = 8, max = 72, message = "密码长度须在 8 到 72 位之间")
            String password,

            @Size(max = 64, message = "昵称不能超过 64 位")
            String nickname,

            @Email(message = "邮箱格式不正确")
            @Size(max = 128, message = "邮箱长度不能超过 128 位")
            String email,

            @Size(max = 64, message = "邀请码长度不能超过 64 位")
            String inviteCode
    ) {}

    public record LoginRequest(
            @NotBlank(message = "用户名或邮箱不能为空")
            String account,

            @NotBlank(message = "密码不能为空")
            String password
    ) {}

    public record RefreshTokenRequest(
            @NotBlank(message = "Refresh Token 不能为空")
            String refreshToken
    ) {}

    public record AuthTokenResponse(
            String accessToken,
            String refreshToken,
            String tokenType,
            long expiresInSeconds,
            UserDtos.UserProfileResponse user
    ) {}
}
