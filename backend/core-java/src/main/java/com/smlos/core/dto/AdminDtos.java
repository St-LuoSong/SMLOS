package com.smlos.core.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

public final class AdminDtos {

    private AdminDtos() {
    }

    public record AdminSettingsResponse(
            String brandName,
            String registrationMode,
            int largeDocPageThreshold
    ) {}

    public record UpdateAdminSettingsRequest(
            @NotBlank(message = "系统展示名称不能为空")
            @Size(min = 1, max = 64, message = "系统展示名称不能超过 64 字")
            String brandName,

            @NotBlank(message = "注册模式不能为空")
            @Pattern(regexp = "^(OPEN|INVITE_ONLY)$", message = "注册模式仅支持 OPEN 或 INVITE_ONLY")
            String registrationMode,

            @Min(value = 5, message = "超大文档页数阈值不能小于 5")
            @Max(value = 2000, message = "超大文档页数阈值不能超过 2000")
            int largeDocPageThreshold
    ) {}

    public record CreateInviteCodeRequest(
            @Size(min = 4, max = 32, message = "自定义邀请码长度须在 4 到 32 位之间")
            @Pattern(regexp = "^[A-Za-z0-9_-]*$", message = "邀请码仅允许字母、数字、下划线或连字符")
            String code,

            @Min(value = 1, message = "最大使用次数不能小于 1")
            @Max(value = 10000, message = "最大使用次数不能超过 10000")
            Integer maxUses,

            @Min(value = 1, message = "有效期天数不能小于 1")
            @Max(value = 365, message = "有效期天数不能超过 365")
            Integer validDays
    ) {}

    public record InviteCodeResponse(
            String id,
            String code,
            int maxUses,
            int usedCount,
            boolean enabled,
            boolean expired,
            LocalDateTime expiresAt,
            LocalDateTime createdAt
    ) {}
}
