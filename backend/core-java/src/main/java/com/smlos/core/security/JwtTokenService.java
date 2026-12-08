package com.smlos.core.security;

import com.smlos.core.common.BusinessException;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.entity.SysUser;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

@Service
public class JwtTokenService {

    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_REFRESH = "refresh";

    private static final String DEFAULT_SECRET = "smlos-dev-jwt-secret-key-please-change-in-prod-2026";
    private static final long DEFAULT_ACCESS_MINUTES = 120L;
    private static final long DEFAULT_REFRESH_DAYS = 7L;

    private final SecretKey signingKey;
    private final Duration accessExpiration;
    private final Duration refreshExpiration;

    public JwtTokenService(SmlosProperties properties) {
        SmlosProperties.Auth auth = properties.auth();
        String secret = (auth != null && auth.jwtSecret() != null && !auth.jwtSecret().isBlank())
                ? auth.jwtSecret()
                : DEFAULT_SECRET;
        long accessMin = (auth != null && auth.accessTokenExpirationMinutes() > 0)
                ? auth.accessTokenExpirationMinutes()
                : DEFAULT_ACCESS_MINUTES;
        long refreshDays = (auth != null && auth.refreshTokenExpirationDays() > 0)
                ? auth.refreshTokenExpirationDays()
                : DEFAULT_REFRESH_DAYS;

        this.signingKey = deriveKey(secret);
        this.accessExpiration = Duration.ofMinutes(accessMin);
        this.refreshExpiration = Duration.ofDays(refreshDays);
    }

    public IssuedToken issueAccessToken(SysUser user, Long sessionId, String jti) {
        return issueToken(user, sessionId, jti, TOKEN_TYPE_ACCESS, accessExpiration);
    }

    public IssuedToken issueRefreshToken(SysUser user, Long sessionId, String jti) {
        return issueToken(user, sessionId, jti, TOKEN_TYPE_REFRESH, refreshExpiration);
    }

    public ParsedJwt parseToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            Long userId = Long.parseLong(claims.getSubject());
            String username = claims.get("username", String.class);
            String role = claims.get("role", String.class);
            String sidStr = claims.get("sid", String.class);
            Long sessionId = sidStr != null ? Long.parseLong(sidStr) : null;
            String tokenType = claims.get("type", String.class);
            String jti = claims.getId();
            Instant expiresAt = claims.getExpiration().toInstant();

            if (username == null || role == null || sessionId == null || jti == null || tokenType == null) {
                throw BusinessException.unauthorized(40102, "无效的身份令牌");
            }
            return new ParsedJwt(userId, username, role, sessionId, jti, tokenType, expiresAt);
        } catch (BusinessException ex) {
            throw ex;
        } catch (JwtException | IllegalArgumentException ex) {
            throw BusinessException.unauthorized(40102, "身份令牌无效或已过期");
        }
    }

    public long getAccessExpirationSeconds() {
        return accessExpiration.toSeconds();
    }

    private IssuedToken issueToken(SysUser user, Long sessionId, String jti, String tokenType, Duration ttl) {
        Instant now = Instant.now();
        Instant exp = now.plus(ttl);
        String token = Jwts.builder()
                .id(jti)
                .subject(String.valueOf(user.getId()))
                .claim("username", user.getUsername())
                .claim("role", user.getRole())
                .claim("sid", String.valueOf(sessionId))
                .claim("type", tokenType)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey)
                .compact();
        return new IssuedToken(token, exp);
    }

    private SecretKey deriveKey(String secret) {
        byte[] raw = secret.getBytes(StandardCharsets.UTF_8);
        if (raw.length >= 32) {
            return Keys.hmacShaKeyFor(raw);
        }
        try {
            byte[] hashed = MessageDigest.getInstance("SHA-256").digest(raw);
            return Keys.hmacShaKeyFor(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    public record IssuedToken(String token, Instant expiresAt) {}

    public record ParsedJwt(
            Long userId,
            String username,
            String role,
            Long sessionId,
            String jti,
            String tokenType,
            Instant expiresAt
    ) {}
}
