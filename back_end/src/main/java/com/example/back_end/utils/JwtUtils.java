package com.example.back_end.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JwtUtils {
    private final SecretKey secretKey;
    private final JwtParser jwtParser;
    private final long accessExpireMs = 2 * 60 * 60 * 1000L; // 2小时短Token
    private final long refreshExpireMs = 7 * 24 * 60 * 60 * 1000L;

    public JwtUtils(@Value("${app.jwt.secret:}") String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET 环境变量未配置，请在启动前设置 JWT_SECRET");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        byte[] finalBytes = keyBytes.length < 32 ? Arrays.copyOf(keyBytes, 32) : keyBytes;
        this.secretKey = Keys.hmacShaKeyFor(finalBytes);
        // JwtParser 不可变且线程安全，构造时一次性构建，避免每次请求重复实例化
        this.jwtParser = Jwts.parser().verifyWith(this.secretKey).build();
    }

    public String generateToken(Long userId, String email) {
        return buildToken(userId, email, "access", accessExpireMs);
    }

    public String generateRefreshToken(Long userId, String email) {
        return buildToken(userId, email, "refresh", refreshExpireMs);
    }

    // type claim 区分 access/refresh：validateToken/validateRefreshToken 据此防止类型混淆（refresh 不能当 access 用）
    private String buildToken(Long userId, String email, String type, long expireMs) {
        return Jwts.builder()
                .subject(email)
                .claim("userId", userId)
                .claim("type", type)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + expireMs))
                .signWith(secretKey)
                .compact();
    }

    public String getEmailFromToken(String token) {
        return parseClaims(token).getSubject();
    }

    public Long getUserIdFromToken(String token) {
        return parseClaims(token).get("userId", Long.class);
    }

    public Claims parseClaimsIfValid(String token) {
        return parseTypedClaimsIfValid(token, "access");
    }

    public Claims parseRefreshClaimsIfValid(String token) {
        return parseTypedClaimsIfValid(token, "refresh");
    }

    public boolean validateToken(String token) {
        return parseClaimsIfValid(token) != null;
    }

    public boolean validateRefreshToken(String token) {
        return parseRefreshClaimsIfValid(token) != null;
    }

    public Date getExpiration(String token) {
        return parseClaims(token).getExpiration();
    }

    private Claims parseTypedClaimsIfValid(String token, String expectedType) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            Claims claims = parseClaims(token);
            return expectedType.equals(claims.get("type", String.class)) ? claims : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Claims parseClaims(String token) {
        return jwtParser.parseSignedClaims(token).getPayload();
    }
}
