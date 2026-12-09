package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.UserDtos;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.UserSession;
import com.smlos.core.entity.Workgroup;
import com.smlos.core.entity.WorkgroupMember;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.UserSessionMapper;
import com.smlos.core.mapper.WorkgroupMapper;
import com.smlos.core.mapper.WorkgroupMemberMapper;
import org.springframework.beans.factory.annotation.Autowired;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.JwtTokenService;
import com.smlos.core.security.TokenBlacklistService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class UserProfileService {

    private final SysUserMapper sysUserMapper;
    private final UserSessionMapper userSessionMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final PasswordEncoder passwordEncoder;
    private final TokenBlacklistService tokenBlacklistService;
    private final JwtTokenService jwtTokenService;

    @Autowired(required = false)
    private WorkgroupMapper workgroupMapper;

    @Autowired(required = false)
    private WorkgroupMemberMapper workgroupMemberMapper;
    private final ObjectMapper objectMapper;

    public UserProfileService(
            SysUserMapper sysUserMapper,
            UserSessionMapper userSessionMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            PasswordEncoder passwordEncoder,
            TokenBlacklistService tokenBlacklistService,
            JwtTokenService jwtTokenService,
            ObjectMapper objectMapper
    ) {
        this.sysUserMapper = sysUserMapper;
        this.userSessionMapper = userSessionMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.passwordEncoder = passwordEncoder;
        this.tokenBlacklistService = tokenBlacklistService;
        this.jwtTokenService = jwtTokenService;
        this.objectMapper = objectMapper;
    }

    public UserDtos.UserProfileResponse getCurrentProfile(Long userId) {
        SysUser user = requireActiveUser(userId);
        return toProfileResponse(user);
    }

    public UserDtos.UserProfileResponse toProfileResponse(SysUser user) {
        Long ownedKbCount = knowledgeBaseMapper.selectCount(
                new LambdaQueryWrapper<KnowledgeBase>().eq(KnowledgeBase::getOwnerUserId, user.getId())
        );
        Long sharedKbCount = knowledgeBaseMapper.selectCount(
                new LambdaQueryWrapper<KnowledgeBase>()
                        .eq(KnowledgeBase::getOwnerUserId, user.getId())
                        .gt(KnowledgeBase::getSharedGroupCount, 0)
        );
        return new UserDtos.UserProfileResponse(
                String.valueOf(user.getId()),
                user.getUsername(),
                user.getEmail(),
                user.getNickname(),
                user.getAvatarUrl(),
                user.getBio(),
                user.getRole(),
                user.getThemePreference() != null ? user.getThemePreference() : "system",
                parsePreferences(user.getPreferencesJson()),
                ownedKbCount != null ? ownedKbCount : 0L,
                sharedKbCount != null ? sharedKbCount : 0L,
                user.getCreatedAt()
        );
    }

    @Transactional
    public UserDtos.UserProfileResponse updateProfile(Long userId, UserDtos.UpdateProfileRequest request) {
        SysUser user = requireActiveUser(userId);
        String normalizedEmail = normalizeOptional(request.email());
        if (normalizedEmail != null) {
            Long dupEmail = sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getEmail, normalizedEmail)
                            .ne(SysUser::getId, userId)
            );
            if (dupEmail != null && dupEmail > 0) {
                throw BusinessException.conflict(40902, "该邮箱已被其他账号使用");
            }
        }
        user.setNickname(request.nickname().trim());
        user.setEmail(normalizedEmail);
        user.setAvatarUrl(normalizeOptional(request.avatarUrl()));
        user.setBio(normalizeOptional(request.bio()));
        sysUserMapper.updateById(user);
        return toProfileResponse(sysUserMapper.selectById(userId));
    }

    @Transactional
    public UserDtos.UserProfileResponse updatePreferences(Long userId, UserDtos.UpdatePreferencesRequest request) {
        SysUser user = requireActiveUser(userId);
        if (request.themePreference() != null && !request.themePreference().isBlank()) {
            user.setThemePreference(request.themePreference().trim());
        }
        UserDtos.UserPreferences current = parsePreferences(user.getPreferencesJson());
        UserDtos.UserPreferences merged = new UserDtos.UserPreferences(
                request.emailNotification() != null ? request.emailNotification() : current.emailNotification(),
                request.taskCompletionNotice() != null ? request.taskCompletionNotice() : current.taskCompletionNotice(),
                request.profileVisibleToGroup() != null ? request.profileVisibleToGroup() : current.profileVisibleToGroup()
        );
        user.setPreferencesJson(writePreferences(merged));
        sysUserMapper.updateById(user);
        return toProfileResponse(sysUserMapper.selectById(userId));
    }

    @Transactional
    public int changePassword(AuthenticatedUser currentUser, UserDtos.ChangePasswordRequest request) {
        SysUser user = requireActiveUser(currentUser.userId());
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw BusinessException.badRequest(40010, "当前密码不正确");
        }
        if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
            throw BusinessException.badRequest(40011, "新密码不能与原密码相同");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        sysUserMapper.updateById(user);

        List<UserSession> otherSessions = userSessionMapper.selectList(
                new LambdaQueryWrapper<UserSession>()
                        .eq(UserSession::getUserId, currentUser.userId())
                        .eq(UserSession::getRevoked, 0)
                        .ne(UserSession::getId, currentUser.sessionId())
        );
        Instant fallbackExpiry = Instant.now().plusSeconds(jwtTokenService.getAccessExpirationSeconds());
        for (UserSession session : otherSessions) {
            session.setRevoked(1);
            userSessionMapper.updateById(session);
            tokenBlacklistService.blacklist(session.getAccessJti(), fallbackExpiry);
        }
        return otherSessions.size();
    }

    public List<UserDtos.UserSessionResponse> listSessions(AuthenticatedUser currentUser) {
        LocalDateTime now = LocalDateTime.now();
        List<UserSession> sessions = userSessionMapper.selectList(
                new LambdaQueryWrapper<UserSession>()
                        .eq(UserSession::getUserId, currentUser.userId())
                        .eq(UserSession::getRevoked, 0)
                        .gt(UserSession::getExpiresAt, now)
                        .orderByDesc(UserSession::getLastActiveAt)
        );
        return sessions.stream()
                .map(session -> new UserDtos.UserSessionResponse(
                        String.valueOf(session.getId()),
                        session.getDeviceInfo(),
                        session.getIpAddress(),
                        session.getId().equals(currentUser.sessionId()),
                        session.getLastActiveAt(),
                        session.getCreatedAt(),
                        session.getExpiresAt()
                ))
                .toList();
    }

    @Transactional
    public void revokeSession(AuthenticatedUser currentUser, Long sessionId) {
        UserSession session = userSessionMapper.selectById(sessionId);
        if (session == null || !currentUser.userId().equals(session.getUserId())) {
            throw BusinessException.notFound(40401, "会话不存在或无权操作");
        }
        if (Integer.valueOf(1).equals(session.getRevoked())) {
            return;
        }
        session.setRevoked(1);
        userSessionMapper.updateById(session);
        Instant expiry = session.getId().equals(currentUser.sessionId())
                ? currentUser.expiresAt()
                : Instant.now().plusSeconds(jwtTokenService.getAccessExpirationSeconds());
        tokenBlacklistService.blacklist(session.getAccessJti(), expiry);
    }

    @Transactional
    public void deleteAccount(AuthenticatedUser currentUser, UserDtos.DeleteAccountRequest request) {
        SysUser user = requireActiveUser(currentUser.userId());
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw BusinessException.badRequest(40010, "当前密码不正确，无法注销账号");
        }

        // REQ-002 强约束：名下存在已共享给工作组的知识库时阻止直接注销
        Long sharedKbCount = knowledgeBaseMapper.selectCount(
                new LambdaQueryWrapper<KnowledgeBase>()
                        .eq(KnowledgeBase::getOwnerUserId, user.getId())
                        .gt(KnowledgeBase::getSharedGroupCount, 0)
        );
        if (sharedKbCount != null && sharedKbCount > 0) {
            throw BusinessException.conflict(
                    40901,
                    "当前账号名下存在 " + sharedKbCount + " 个已共享给工作组的知识库，请先转让所有权或主动解散共享后再执行注销"
            );
        }

        // REQ-002 强约束：名下存在含其他成员的工作组组长身份时阻止直接注销（须先转让组长或解散工作组）
        if (workgroupMapper != null && workgroupMemberMapper != null) {
            List<Workgroup> ownedGroups = workgroupMapper.selectList(
                    new LambdaQueryWrapper<Workgroup>().eq(Workgroup::getOwnerUserId, user.getId())
            );
            for (Workgroup grp : ownedGroups) {
                Long memberCnt = workgroupMemberMapper.selectCount(
                        new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getGroupId, grp.getId())
                );
                if (memberCnt != null && memberCnt > 1) {
                    throw BusinessException.conflict(
                            40902,
                            "当前账号仍是工作组「" + grp.getName() + "」的组长（含其他成员），请先转让组长所有权或解散该工作组后再执行注销"
                    );
                }
            }
        }

        // 防止系统最后一名管理员误注销
        if ("ADMIN".equals(user.getRole())) {
            Long activeAdmins = sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getRole, "ADMIN")
                            .eq(SysUser::getStatus, 1)
            );
            if (activeAdmins != null && activeAdmins <= 1) {
                throw BusinessException.conflict(40903, "系统至少需要保留一名启用状态的管理员，无法直接注销");
            }
        }

        List<UserSession> activeSessions = userSessionMapper.selectList(
                new LambdaQueryWrapper<UserSession>()
                        .eq(UserSession::getUserId, user.getId())
                        .eq(UserSession::getRevoked, 0)
        );
        Instant fallbackExpiry = Instant.now().plusSeconds(jwtTokenService.getAccessExpirationSeconds());
        for (UserSession session : activeSessions) {
            session.setRevoked(1);
            userSessionMapper.updateById(session);
            tokenBlacklistService.blacklist(session.getAccessJti(), fallbackExpiry);
        }

        String suffix = "__del_" + user.getId();
        user.setUsername(truncateWithSuffix(user.getUsername(), suffix, 64));
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            user.setEmail(truncateWithSuffix(user.getEmail(), suffix, 128));
        }
        user.setStatus(0);
        sysUserMapper.updateById(user);
        sysUserMapper.deleteById(user.getId());
    }

    private SysUser requireActiveUser(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw BusinessException.unauthorized(40104, "账号不存在或已被禁用");
        }
        return user;
    }

    private UserDtos.UserPreferences parsePreferences(String json) {
        if (json == null || json.isBlank()) {
            return UserDtos.UserPreferences.defaults();
        }
        try {
            return objectMapper.readValue(json, UserDtos.UserPreferences.class);
        } catch (Exception ignored) {
            return UserDtos.UserPreferences.defaults();
        }
    }

    private String writePreferences(UserDtos.UserPreferences preferences) {
        try {
            return objectMapper.writeValueAsString(preferences);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize user preferences", ex);
        }
    }

    private String normalizeOptional(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String truncateWithSuffix(String value, String suffix, int maxLen) {
        int allowedPrefix = Math.max(1, maxLen - suffix.length());
        String prefix = value.length() > allowedPrefix ? value.substring(0, allowedPrefix) : value;
        return prefix + suffix;
    }
}
