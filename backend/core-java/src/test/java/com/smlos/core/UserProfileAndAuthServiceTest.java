package com.smlos.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.dto.AuthDtos;
import com.smlos.core.dto.UserDtos;
import com.smlos.core.entity.SysInviteCode;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.UserSession;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysInviteCodeMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.UserSessionMapper;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.JwtTokenService;
import com.smlos.core.security.TokenBlacklistService;
import com.smlos.core.service.AuthService;
import com.smlos.core.service.SystemSettingService;
import com.smlos.core.service.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserProfileAndAuthServiceTest {

    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private SysInviteCodeMapper sysInviteCodeMapper;
    @Mock
    private UserSessionMapper userSessionMapper;
    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private SystemSettingService systemSettingService;
    @Mock
    private TokenBlacklistService tokenBlacklistService;

    private PasswordEncoder passwordEncoder;
    private JwtTokenService jwtTokenService;
    private UserProfileService userProfileService;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        SmlosProperties props = new SmlosProperties(
                new SmlosProperties.Brand("SMLOS 智学助手"),
                new SmlosProperties.Cors(List.of("http://localhost:5173")),
                new SmlosProperties.Auth("unit-test-jwt-secret-key-length-is-over-32-bytes", 60, 7, null),
                null,
                null,
                new SmlosProperties.Crypto("unit-test-aes-key-32-bytes-long!"),
                null
        );
        jwtTokenService = new JwtTokenService(props);
        userProfileService = new UserProfileService(
                sysUserMapper,
                userSessionMapper,
                knowledgeBaseMapper,
                passwordEncoder,
                tokenBlacklistService,
                jwtTokenService,
                new ObjectMapper()
        );
        authService = new AuthService(
                sysUserMapper,
                sysInviteCodeMapper,
                userSessionMapper,
                systemSettingService,
                userProfileService,
                passwordEncoder,
                jwtTokenService,
                tokenBlacklistService
        );
    }

    @Test
    void deleteAccountBlockedWhenUserOwnsSharedKnowledgeBase() {
        SysUser user = new SysUser();
        user.setId(2001L);
        user.setUsername("bob");
        user.setRole("USER");
        user.setStatus(1);
        user.setPasswordHash(passwordEncoder.encode("Secret@123"));

        when(sysUserMapper.selectById(2001L)).thenReturn(user);
        when(knowledgeBaseMapper.selectCount(any())).thenReturn(2L);

        AuthenticatedUser principal = new AuthenticatedUser(2001L, "bob", "USER", 3001L, "jti-1", Instant.now().plusSeconds(3600));

        assertThatThrownBy(() -> userProfileService.deleteAccount(principal, new UserDtos.DeleteAccountRequest("Secret@123")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(be.getCode()).isEqualTo(40901);
                    assertThat(be.getMessage()).contains("已共享给工作组");
                });

        verify(sysUserMapper, never()).deleteById(2001L);
    }

    @Test
    void deleteAccountSucceedsAndRevokesSessionsWhenNoSharedKb() {
        SysUser user = new SysUser();
        user.setId(2002L);
        user.setUsername("carol");
        user.setEmail("carol@example.com");
        user.setRole("USER");
        user.setStatus(1);
        user.setPasswordHash(passwordEncoder.encode("Secret@123"));

        UserSession session = new UserSession();
        session.setId(4001L);
        session.setUserId(2002L);
        session.setAccessJti("jti-carol-1");
        session.setRevoked(0);

        when(sysUserMapper.selectById(2002L)).thenReturn(user);
        when(knowledgeBaseMapper.selectCount(any())).thenReturn(0L);
        when(userSessionMapper.selectList(any())).thenReturn(List.of(session));

        AuthenticatedUser principal = new AuthenticatedUser(2002L, "carol", "USER", 4001L, "jti-carol-1", Instant.now().plusSeconds(3600));
        userProfileService.deleteAccount(principal, new UserDtos.DeleteAccountRequest("Secret@123"));

        assertThat(session.getRevoked()).isEqualTo(1);
        assertThat(user.getStatus()).isEqualTo(0);
        assertThat(user.getUsername()).contains("__del_2002");
        verify(tokenBlacklistService).blacklist(eq("jti-carol-1"), any());
        verify(sysUserMapper).deleteById(2002L);
    }

    @Test
    void inviteOnlyModeRejectsRegistrationWithoutInviteCode() {
        when(sysUserMapper.selectCount(any())).thenReturn(0L);
        when(systemSettingService.getRegistrationMode()).thenReturn(SystemSettingService.REG_MODE_INVITE_ONLY);

        AuthDtos.RegisterRequest req = new AuthDtos.RegisterRequest("newuser", "StrongPass@1", "New", null, "");
        assertThatThrownBy(() -> authService.register(req, "JUnit", "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(40020));
    }

    @Test
    void inviteOnlyModeRejectsExhaustedInviteCode() {
        when(sysUserMapper.selectCount(any())).thenReturn(0L);
        when(systemSettingService.getRegistrationMode()).thenReturn(SystemSettingService.REG_MODE_INVITE_ONLY);
        SysInviteCode invite = new SysInviteCode();
        invite.setId(88L);
        invite.setCode("SMLOS-TEST");
        when(sysInviteCodeMapper.selectOne(any())).thenReturn(invite);
        when(sysInviteCodeMapper.consumeIfAvailable(eq(88L), any())).thenReturn(0);

        AuthDtos.RegisterRequest req = new AuthDtos.RegisterRequest("newuser", "StrongPass@1", "New", null, "SMLOS-TEST");
        assertThatThrownBy(() -> authService.register(req, "JUnit", "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(40022));
    }
}
