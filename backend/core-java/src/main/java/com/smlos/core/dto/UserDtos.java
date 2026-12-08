package com.smlos.core.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

public final class UserDtos {

    private UserDtos() {
    }

    public record UserPreferences(
            boolean emailNotification,
            boolean taskCompletionNotice,
            boolean profileVisibleToGroup
    ) {
        public static UserPreferences defaults() {
            return new UserPreferences(true, true, true);
        }
    }

    public record UserProfileResponse(
            String id,
            String username,
            String email,
            String nickname,
            String avatarUrl,
            String bio,
            String role,
            String themePreference,
            UserPreferences preferences,
            long ownedKbCount,
            long sharedKbCount,
            LocalDateTime createdAt
    ) {}

    public record UpdateProfileRequest(
            @NotBlank(message = "昵称不能为空")
            @Size(min = 1, max = 64, message = "昵称长度须在 1 到 64 位之间")
            String nickname,

            @Email(message = "邮箱格式不正确")
            @Size(max = 128, message = "邮箱长度不能超过 128 位")
            String email,

            @Size(max = 512, message = "头像地址长度不能超过 512 位")
            String avatarUrl,

            @Size(max = 500, message = "个人简介不能超过 500 字")
            String bio
    ) {}

    public record UpdatePreferencesRequest(
            @Pattern(regexp = "^(system|light|dark)$", message = "主题偏好仅支持 system / light / dark")
            String themePreference,
            Boolean emailNotification,
            Boolean taskCompletionNotice,
            Boolean profileVisibleToGroup
    ) {}

    public record ChangePasswordRequest(
            @NotBlank(message = "原密码不能为空")
            String currentPassword,

            @NotBlank(message = "新密码不能为空")
            @Size(min = 8, max = 72, message = "新密码长度须在 8 到 72 位之间")
            String newPassword
    ) {}

    public record DeleteAccountRequest(
            @NotBlank(message = "请输入当前密码以确认注销")
            String currentPassword
    ) {}

    public record UserSessionResponse(
            String id,
            String deviceInfo,
            String ipAddress,
            boolean current,
            LocalDateTime lastActiveAt,
            LocalDateTime createdAt,
            LocalDateTime expiresAt
    ) {}
}
