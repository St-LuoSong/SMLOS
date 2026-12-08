package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AdminDtos;
import com.smlos.core.entity.SysInviteCode;
import com.smlos.core.mapper.SysInviteCodeMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class AdminService {

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SystemSettingService systemSettingService;
    private final SysInviteCodeMapper sysInviteCodeMapper;

    public AdminService(SystemSettingService systemSettingService, SysInviteCodeMapper sysInviteCodeMapper) {
        this.systemSettingService = systemSettingService;
        this.sysInviteCodeMapper = sysInviteCodeMapper;
    }

    public AdminDtos.AdminSettingsResponse getSettings() {
        return new AdminDtos.AdminSettingsResponse(
                systemSettingService.getBrandName(),
                systemSettingService.getRegistrationMode(),
                systemSettingService.getLargeDocPageThreshold()
        );
    }

    @Transactional
    public AdminDtos.AdminSettingsResponse updateSettings(Long adminUserId, AdminDtos.UpdateAdminSettingsRequest request) {
        systemSettingService.upsert(
                SystemSettingService.KEY_BRAND_NAME,
                request.brandName().trim(),
                "前端产品展示名称，支持配置化替换",
                adminUserId
        );
        systemSettingService.upsert(
                SystemSettingService.KEY_REGISTRATION_MODE,
                request.registrationMode().trim(),
                "注册准入模式：OPEN（开放注册）/ INVITE_ONLY（邀请码注册）",
                adminUserId
        );
        systemSettingService.upsert(
                SystemSettingService.KEY_LARGE_DOC_THRESHOLD,
                String.valueOf(request.largeDocPageThreshold()),
                "超大文档阈值（超过该页数时阶段 2 知识深化需手动确认触发）",
                adminUserId
        );
        return getSettings();
    }

    public List<AdminDtos.InviteCodeResponse> listInviteCodes() {
        List<SysInviteCode> codes = sysInviteCodeMapper.selectList(
                new LambdaQueryWrapper<SysInviteCode>().orderByDesc(SysInviteCode::getCreatedAt)
        );
        LocalDateTime now = LocalDateTime.now();
        return codes.stream().map(code -> toInviteResponse(code, now)).toList();
    }

    @Transactional
    public AdminDtos.InviteCodeResponse createInviteCode(Long adminUserId, AdminDtos.CreateInviteCodeRequest request) {
        String codeText = (request.code() != null && !request.code().isBlank())
                ? request.code().trim().toUpperCase()
                : generateCode();

        Long dup = sysInviteCodeMapper.selectCount(
                new LambdaQueryWrapper<SysInviteCode>().eq(SysInviteCode::getCode, codeText)
        );
        if (dup != null && dup > 0) {
            throw BusinessException.conflict(40905, "邀请码已存在，请更换后重试");
        }

        int maxUses = request.maxUses() != null ? request.maxUses() : 5;
        LocalDateTime expiresAt = request.validDays() != null
                ? LocalDateTime.now().plusDays(request.validDays())
                : null;

        SysInviteCode invite = new SysInviteCode();
        invite.setCode(codeText);
        invite.setMaxUses(maxUses);
        invite.setUsedCount(0);
        invite.setExpiresAt(expiresAt);
        invite.setCreatedBy(adminUserId);
        invite.setEnabled(1);
        sysInviteCodeMapper.insert(invite);

        SysInviteCode saved = sysInviteCodeMapper.selectById(invite.getId());
        return toInviteResponse(saved, LocalDateTime.now());
    }

    @Transactional
    public AdminDtos.InviteCodeResponse toggleInviteCode(Long id) {
        SysInviteCode invite = sysInviteCodeMapper.selectById(id);
        if (invite == null) {
            throw BusinessException.notFound(40402, "邀请码不存在");
        }
        invite.setEnabled(Integer.valueOf(1).equals(invite.getEnabled()) ? 0 : 1);
        sysInviteCodeMapper.updateById(invite);
        return toInviteResponse(invite, LocalDateTime.now());
    }

    private AdminDtos.InviteCodeResponse toInviteResponse(SysInviteCode invite, LocalDateTime now) {
        boolean expired = invite.getExpiresAt() != null && invite.getExpiresAt().isBefore(now);
        return new AdminDtos.InviteCodeResponse(
                String.valueOf(invite.getId()),
                invite.getCode(),
                invite.getMaxUses() != null ? invite.getMaxUses() : 1,
                invite.getUsedCount() != null ? invite.getUsedCount() : 0,
                Integer.valueOf(1).equals(invite.getEnabled()),
                expired,
                invite.getExpiresAt(),
                invite.getCreatedAt()
        );
    }

    private String generateCode() {
        StringBuilder sb = new StringBuilder("SMLOS-");
        for (int i = 0; i < 8; i++) {
            sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return sb.toString();
    }
}
