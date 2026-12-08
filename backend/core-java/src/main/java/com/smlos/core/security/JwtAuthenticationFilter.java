package com.smlos.core.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.ApiResponse;
import com.smlos.core.common.BusinessException;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.UserSession;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.UserSessionMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenService jwtTokenService;
    private final TokenBlacklistService tokenBlacklistService;
    private final ObjectProvider<SysUserMapper> sysUserMapperProvider;
    private final ObjectProvider<UserSessionMapper> userSessionMapperProvider;
    private final ObjectMapper objectMapper;

    public JwtAuthenticationFilter(
            JwtTokenService jwtTokenService,
            TokenBlacklistService tokenBlacklistService,
            ObjectProvider<SysUserMapper> sysUserMapperProvider,
            ObjectProvider<UserSessionMapper> userSessionMapperProvider,
            ObjectMapper objectMapper
    ) {
        this.jwtTokenService = jwtTokenService;
        this.tokenBlacklistService = tokenBlacklistService;
        this.sysUserMapperProvider = sysUserMapperProvider;
        this.userSessionMapperProvider = userSessionMapperProvider;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path != null && path.startsWith("/internal/v1/callbacks/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = header.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            writeUnauthorized(response, 40102, "身份令牌缺失");
            return;
        }

        try {
            JwtTokenService.ParsedJwt parsed = jwtTokenService.parseToken(token);
            if (!JwtTokenService.TOKEN_TYPE_ACCESS.equals(parsed.tokenType())) {
                writeUnauthorized(response, 40102, "请使用有效的访问令牌");
                return;
            }
            if (tokenBlacklistService.isBlacklisted(parsed.jti())) {
                writeUnauthorized(response, 40103, "登录会话已退出或失效，请重新登录");
                return;
            }

            UserSessionMapper sessionMapper = userSessionMapperProvider.getIfAvailable();
            if (sessionMapper != null) {
                UserSession session = sessionMapper.selectById(parsed.sessionId());
                if (session == null
                        || !parsed.userId().equals(session.getUserId())
                        || Integer.valueOf(1).equals(session.getRevoked())
                        || !parsed.jti().equals(session.getAccessJti())
                        || (session.getExpiresAt() != null && session.getExpiresAt().isBefore(LocalDateTime.now()))) {
                    writeUnauthorized(response, 40103, "登录会话已失效，请重新登录");
                    return;
                }
            }

            String effectiveRole = parsed.role();
            String effectiveUsername = parsed.username();
            SysUserMapper userMapper = sysUserMapperProvider.getIfAvailable();
            if (userMapper != null) {
                SysUser user = userMapper.selectById(parsed.userId());
                if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
                    writeUnauthorized(response, 40104, "账号不存在或已被禁用");
                    return;
                }
                effectiveRole = user.getRole();
                effectiveUsername = user.getUsername();
            }

            AuthenticatedUser principal = new AuthenticatedUser(
                    parsed.userId(),
                    effectiveUsername,
                    effectiveRole,
                    parsed.sessionId(),
                    parsed.jti(),
                    parsed.expiresAt()
            );
            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    principal,
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + effectiveRole))
            );
            SecurityContextHolder.getContext().setAuthentication(auth);
            filterChain.doFilter(request, response);
        } catch (BusinessException ex) {
            SecurityContextHolder.clearContext();
            writeUnauthorized(response, ex.getCode(), ex.getMessage());
        }
    }

    private void writeUnauthorized(HttpServletResponse response, int code, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.error(code, message)));
    }
}
