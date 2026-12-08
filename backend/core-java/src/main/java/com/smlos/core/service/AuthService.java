package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.AuthDtos;
import com.smlos.core.entity.SysInviteCode;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.UserSession;
import com.smlos.core.mapper.SysInviteCodeMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.UserSessionMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.JwtTokenService;
import com.smlos.core.security.TokenBlacklistService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

@Service
public class AuthService {

    private final SysUserMapper sysUserMapper;
    private final SysInviteCodeMapper sysInviteCodeMapper;
    private final UserSessionMapper userSessionMapper;
    private final SystemSettingService systemSettingService;
    private final UserProfileService userProfileService;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final TokenBlacklistService tokenBlacklistService;

    public AuthService(
            SysUserMapper sysUserMapper,
            SysInviteCodeMapper sysInviteCodeMapper,
            UserSessionMapper userSessionMapper,
            SystemSettingService systemSettingService,
            UserProfileService userProfileService,
            PasswordEncoder passwordEncoder,
            JwtTokenService jwtTokenService,
            TokenBlacklistService tokenBlacklistService
    ) {
        this.sysUserMapper = sysUserMapper;
        this.sysInviteCodeMapper = sysInviteCodeMapper;
        this.userSessionMapper = userSessionMapper;
        this.systemSettingService = systemSettingService;
        this.userProfileService = userProfileService;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenService = jwtTokenService;
        this.tokenBlacklistService = tokenBlacklistService;
    }

    @Transactional
    public AuthDtos.AuthTokenResponse register(AuthDtos.RegisterRequest request, String deviceInfo, String ipAddress) {
        String username = request.username().trim();
        String email = request.email() != null && !request.email().isBlank() ? request.email().trim() : null;
        String nickname = request.nickname() != null && !request.nickname().isBlank()
                ? request.nickname().trim()
                : username;

        Long dupUser = sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)
        );
        if (dupUser != null && dupUser > 0) {
            throw BusinessException.conflict(40904, "用户名已存在");
        }
        if (email != null) {
            Long dupEmail = sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>().eq(SysUser::getEmail, email)
            );
            if (dupEmail != null && dupEmail > 0) {
                throw BusinessException.conflict(40902, "邮箱已被注册");
            }
        }

        String regMode = systemSettingService.getRegistrationMode();
        if (SystemSettingService.REG_MODE_INVITE_ONLY.equalsIgnoreCase(regMode)) {
            String rawCode = request.inviteCode() != null ? request.inviteCode().trim() : "";
            if (rawCode.isEmpty()) {
                throw BusinessException.badRequest(40020, "当前系统已开启邀请码注册，请填写有效邀请码");
            }
            SysInviteCode inviteCode = sysInviteCodeMapper.selectOne(
                    new LambdaQueryWrapper<SysInviteCode>().eq(SysInviteCode::getCode, rawCode)
            );
            if (inviteCode == null) {
                throw BusinessException.badRequest(40021, "邀请码无效");
            }
            int updated = sysInviteCodeMapper.consumeIfAvailable(inviteCode.getId(), LocalDateTime.now());
            if (updated == 0) {
                throw BusinessException.badRequest(40022, "邀请码已禁用、过期或达到使用上限");
            }
        }

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setNickname(nickname);
        user.setRole("USER");
        user.setThemePreference("system");
        user.setStatus(1);
        sysUserMapper.insert(user);

        SysUser saved = sysUserMapper.selectById(user.getId());
        return createSessionAndIssueTokens(saved, deviceInfo, ipAddress);
    }

    @Transactional
    public AuthDtos.AuthTokenResponse login(AuthDtos.LoginRequest request, String deviceInfo, String ipAddress) {
        String account = request.account().trim();
        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, account)
                        .or()
                        .eq(SysUser::getEmail, account)
        );
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw BusinessException.unauthorized(40105, "用户名或密码错误");
        }
        if (!Integer.valueOf(1).equals(user.getStatus())) {
            throw BusinessException.forbidden(40301, "该账号已被禁用，请联系管理员");
        }
        return createSessionAndIssueTokens(user, deviceInfo, ipAddress);
    }

    @Transactional
    public AuthDtos.AuthTokenResponse refresh(AuthDtos.RefreshTokenRequest request, String deviceInfo, String ipAddress) {
        JwtTokenService.ParsedJwt parsed = jwtTokenService.parseToken(request.refreshToken().trim());
        if (!JwtTokenService.TOKEN_TYPE_REFRESH.equals(parsed.tokenType())) {
            throw BusinessException.unauthorized(40106, "请提供有效的刷新令牌");
        }

        UserSession session = userSessionMapper.selectById(parsed.sessionId());
        if (session == null
                || !parsed.userId().equals(session.getUserId())
                || Integer.valueOf(1).equals(session.getRevoked())
                || !parsed.jti().equals(session.getRefreshJti())
                || (session.getExpiresAt() != null && session.getExpiresAt().isBefore(LocalDateTime.now()))) {
            throw BusinessException.unauthorized(40107, "刷新令牌已失效，请重新登录");
        }

        SysUser user = sysUserMapper.selectById(parsed.userId());
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw BusinessException.unauthorized(40104, "账号不存在或已被禁用");
        }

        // 将旧 Access Token 立即加入黑名单，并轮换新令牌
        tokenBlacklistService.blacklist(
                session.getAccessJti(),
                Instant.now().plusSeconds(jwtTokenService.getAccessExpirationSeconds())
        );

        String newAccessJti = UUID.randomUUID().toString();
        String newRefreshJti = UUID.randomUUID().toString();
        JwtTokenService.IssuedToken accessToken = jwtTokenService.issueAccessToken(user, session.getId(), newAccessJti);
        JwtTokenService.IssuedToken refreshToken = jwtTokenService.issueRefreshToken(user, session.getId(), newRefreshJti);

        session.setAccessJti(newAccessJti);
        session.setRefreshJti(newRefreshJti);
        if (deviceInfo != null && !deviceInfo.isBlank()) {
            session.setDeviceInfo(deviceInfo);
        }
        if (ipAddress != null && !ipAddress.isBlank()) {
            session.setIpAddress(ipAddress);
        }
        session.setLastActiveAt(LocalDateTime.now());
        session.setExpiresAt(LocalDateTime.ofInstant(refreshToken.expiresAt(), ZoneId.systemDefault()));
        userSessionMapper.updateById(session);

        return new AuthDtos.AuthTokenResponse(
                accessToken.token(),
                refreshToken.token(),
                "Bearer",
                jwtTokenService.getAccessExpirationSeconds(),
                userProfileService.toProfileResponse(user)
        );
    }

    @Transactional
    public void logout(AuthenticatedUser currentUser) {
        UserSession session = userSessionMapper.selectById(currentUser.sessionId());
        if (session != null && currentUser.userId().equals(session.getUserId())) {
            session.setRevoked(1);
            userSessionMapper.updateById(session);
        }
        tokenBlacklistService.blacklist(currentUser.jti(), currentUser.expiresAt());
    }

    private AuthDtos.AuthTokenResponse createSessionAndIssueTokens(SysUser user, String deviceInfo, String ipAddress) {
        String accessJti = UUID.randomUUID().toString();
        String refreshJti = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();

        UserSession session = new UserSession();
        session.setUserId(user.getId());
        session.setAccessJti(accessJti);
        session.setRefreshJti(refreshJti);
        session.setDeviceInfo(deviceInfo);
        session.setIpAddress(ipAddress);
        session.setRevoked(0);
        session.setLastActiveAt(now);
        // 先预写占位过期时间，待签发 RefreshToken 后精准更新
        session.setExpiresAt(now.plusDays(7));
        userSessionMapper.insert(session);

        JwtTokenService.IssuedToken accessToken = jwtTokenService.issueAccessToken(user, session.getId(), accessJti);
        JwtTokenService.IssuedToken refreshToken = jwtTokenService.issueRefreshToken(user, session.getId(), refreshJti);

        session.setExpiresAt(LocalDateTime.ofInstant(refreshToken.expiresAt(), ZoneId.systemDefault()));
        userSessionMapper.updateById(session);

        return new AuthDtos.AuthTokenResponse(
                accessToken.token(),
                refreshToken.token(),
                "Bearer",
                jwtTokenService.getAccessExpirationSeconds(),
                userProfileService.toProfileResponse(user)
        );
    }
}
