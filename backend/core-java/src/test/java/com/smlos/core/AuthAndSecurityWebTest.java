package com.smlos.core;

import com.smlos.core.config.SecurityConfig;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.controller.AdminController;
import com.smlos.core.controller.AuthController;
import com.smlos.core.controller.UserProfileController;
import com.smlos.core.dto.AdminDtos;
import com.smlos.core.dto.UserDtos;
import com.smlos.core.entity.SysUser;
import com.smlos.core.security.JwtAuthenticationFilter;
import com.smlos.core.security.JwtTokenService;
import com.smlos.core.security.TokenBlacklistService;
import com.smlos.core.service.AdminService;
import com.smlos.core.service.AuthService;
import com.smlos.core.service.UserProfileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AuthController.class, UserProfileController.class, AdminController.class})
@Import({
        SecurityConfig.class,
        JwtTokenService.class,
        AuthAndSecurityWebTest.TestPropsConfig.class
})
@TestPropertySource(properties = {
        "smlos.brand.name=SMLOS 智学助手",
        "smlos.cors.allowed-origins=http://localhost:5173",
        "smlos.auth.jwt-secret=test-jwt-secret-key-which-is-definitely-over-32-bytes-long",
        "smlos.auth.access-token-expiration-minutes=60",
        "smlos.auth.refresh-token-expiration-days=7",
        "smlos.ai-python.base-url=http://127.0.0.1:18000",
        "smlos.ai-python.internal-token=test-internal-token",
        "smlos.litellm.base-url=http://127.0.0.1:14000",
        "smlos.litellm.master-key=test-key",
        "smlos.minio.endpoint=http://127.0.0.1:19000",
        "smlos.minio.access-key=test",
        "smlos.minio.secret-key=test",
        "smlos.minio.bucket-raw=raw",
        "smlos.minio.bucket-exports=exports",
        "smlos.minio.bucket-temp=temp"
})
class AuthAndSecurityWebTest {

    @EnableConfigurationProperties(SmlosProperties.class)
    static class TestPropsConfig {}

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService jwtTokenService;

    @MockitoBean
    private TokenBlacklistService tokenBlacklistService;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private UserProfileService userProfileService;

    @MockitoBean
    private AdminService adminService;

    @Test
    void unauthenticatedRequestToProtectedEndpointReturns401Json() throws Exception {
        mockMvc.perform(get("/api/v1/user/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));
    }

    @Test
    void regularUserCanAccessMeButForbiddenOnAdminEndpoint() throws Exception {
        SysUser user = buildUser(1001L, "alice", "USER");
        String accessToken = jwtTokenService.issueAccessToken(user, 5001L, "jti-user-1").token();
        when(tokenBlacklistService.isBlacklisted("jti-user-1")).thenReturn(false);
        when(userProfileService.getCurrentProfile(1001L)).thenReturn(new UserDtos.UserProfileResponse(
                "1001", "alice", "alice@example.com", "Alice", null, null, "USER", "dark",
                UserDtos.UserPreferences.defaults(), 2L, 0L, LocalDateTime.now()
        ));

        mockMvc.perform(get("/api/v1/user/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice"))
                .andExpect(jsonPath("$.data.themePreference").value("dark"));

        mockMvc.perform(get("/api/v1/admin/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
    }

    @Test
    void adminUserCanAccessAdminSettings() throws Exception {
        SysUser admin = buildUser(1L, "admin", "ADMIN");
        String accessToken = jwtTokenService.issueAccessToken(admin, 9001L, "jti-admin-1").token();
        when(tokenBlacklistService.isBlacklisted("jti-admin-1")).thenReturn(false);
        when(adminService.getSettings()).thenReturn(new AdminDtos.AdminSettingsResponse("SMLOS 智学助手", "OPEN", 50));

        mockMvc.perform(get("/api/v1/admin/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.registrationMode").value("OPEN"));
    }

    @Test
    void refreshTokenCannotBeUsedAsAccessToken() throws Exception {
        SysUser user = buildUser(1001L, "alice", "USER");
        String refreshToken = jwtTokenService.issueRefreshToken(user, 5001L, "jti-refresh-1").token();

        mockMvc.perform(get("/api/v1/user/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + refreshToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40102));
    }

    @Test
    void blacklistedTokenIsRejectedWith401() throws Exception {
        SysUser user = buildUser(1001L, "alice", "USER");
        String accessToken = jwtTokenService.issueAccessToken(user, 5001L, "jti-revoked").token();
        when(tokenBlacklistService.isBlacklisted("jti-revoked")).thenReturn(true);

        mockMvc.perform(get("/api/v1/user/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40103));
    }

    @Test
    void registerValidationRejectsWeakPassword() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"ab\",\"password\":\"123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    private SysUser buildUser(Long id, String username, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setStatus(1);
        return user;
    }
}
