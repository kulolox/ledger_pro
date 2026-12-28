package com.example.back_end.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.web.servlet.HandlerInterceptor;

@Slf4j
public class RateLimitInterceptor implements HandlerInterceptor {

    /**
     * 原子限流 Lua 脚本：1 次 RTT 同时完成 INCR + 首次 EXPIRE，消除崩溃导致永久封禁的竞态。
     */
    private static final DefaultRedisScript<Long> INCR_WITH_TTL_SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]); if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]); end; return c;",
            Long.class);

    private static final String WINDOW_SECONDS = "60";

    private final StringRedisTemplate redis;

    public RateLimitInterceptor(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String path = request.getRequestURI();
        String clientIp = getClientIp(request);

        int maxAttempts;
        String prefix;

        if (path.contains("/auth/login")) {
            maxAttempts = 10;
            prefix = "rate:login:";
        } else if (path.contains("/auth/register")) {
            maxAttempts = 5;
            prefix = "rate:register:";
        } else if (path.contains("/auth/send-register-code")) {
            maxAttempts = 5;
            prefix = "rate:reg-code:";
        } else if (path.contains("/auth/send-reset-code")) {
            maxAttempts = 3;
            prefix = "rate:reset-code:";
        } else if (path.contains("/auth/reset-password")) {
            maxAttempts = 5;
            prefix = "rate:reset-pwd:";
        } else if (path.contains("/auth/captcha")) {
            maxAttempts = 30;
            prefix = "rate:captcha:";
        } else {
            return true;
        }

        String key = prefix + clientIp;
        Long count;
        try {
            count = redis.execute(INCR_WITH_TTL_SCRIPT, List.of(key), WINDOW_SECONDS);
        } catch (Exception e) {
            log.error("限流计数失败，本次放行 path={} ip={}", path, clientIp, e);
            return true;
        }

        if (count != null && count > maxAttempts) {
            log.warn("触发限流 path={} ip={} count={} max={}", path, clientIp, count, maxAttempts);
            response.setStatus(200);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":429,\"message\":\"操作过于频繁，请稍后再试\"}");
            return false;
        }

        return true;
    }

    private String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isBlank() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (ip == null || ip.isBlank() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr();
        }
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip != null ? ip : "unknown";
    }
}
