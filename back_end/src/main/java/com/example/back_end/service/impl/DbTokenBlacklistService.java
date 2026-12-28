package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.back_end.entity.TokenBlacklist;
import com.example.back_end.mapper.TokenBlacklistMapper;
import com.example.back_end.service.ITokenBlacklistService;
import com.example.back_end.utils.HashUtils;
import jakarta.annotation.PostConstruct;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 无 Redis 降级模式下的 Token 黑名单服务：
 * 启动时一次性预热未过期黑名单到内存，日常鉴权 O(1) 零查库；注销写入同步落库 + 更新内存。
 */
@Slf4j
public class DbTokenBlacklistService implements ITokenBlacklistService {
    private final TokenBlacklistMapper mapper;
    private final ConcurrentHashMap<String, LocalDateTime> localCache = new ConcurrentHashMap<>();
    private volatile boolean hydrated = false;

    public DbTokenBlacklistService(TokenBlacklistMapper mapper) {
        this.mapper = mapper;
    }

    @PostConstruct
    public void hydrateFromDatabase() {
        try {
            List<TokenBlacklist> active = mapper.selectList(
                    new LambdaQueryWrapper<TokenBlacklist>().gt(TokenBlacklist::getExpiresAt, LocalDateTime.now()));
            if (active != null) {
                for (TokenBlacklist entry : active) {
                    if (entry.getTokenHash() != null && entry.getExpiresAt() != null) {
                        localCache.put(entry.getTokenHash(), entry.getExpiresAt());
                    }
                }
            }
            hydrated = true;
            log.info("DB 黑名单内存预热完成，活跃条目数={}", localCache.size());
        } catch (Exception e) {
            log.warn("DB 黑名单预热失败，将按需回源查询", e);
        }
    }

    @Override
    public void blacklist(String token, long ttlSeconds) {
        if (ttlSeconds <= 0) return;
        String hash = HashUtils.sha256Hex(token);
        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(ttlSeconds);
        TokenBlacklist entry = new TokenBlacklist();
        entry.setTokenHash(hash);
        entry.setExpiresAt(expiresAt);
        mapper.insert(entry);
        localCache.put(hash, expiresAt);
    }

    @Override
    public boolean isBlacklisted(String token) {
        String hash = HashUtils.sha256Hex(token);
        LocalDateTime cachedExpire = localCache.get(hash);
        if (cachedExpire != null) {
            if (cachedExpire.isAfter(LocalDateTime.now())) {
                return true;
            }
            localCache.remove(hash, cachedExpire);
            return false;
        }
        if (hydrated) {
            return false;
        }
        return mapper.selectCount(new LambdaQueryWrapper<TokenBlacklist>()
                        .eq(TokenBlacklist::getTokenHash, hash)
                        .gt(TokenBlacklist::getExpiresAt, LocalDateTime.now()))
                > 0;
    }

    @Scheduled(cron = "0 0 3 * * ?") // 每天凌晨3点定时清理过期Token，防止降级表与内存膨胀
    public void cleanExpiredTokens() {
        LocalDateTime now = LocalDateTime.now();
        localCache.entrySet().removeIf(e -> !e.getValue().isAfter(now));
        int deleted = mapper.delete(new LambdaQueryWrapper<TokenBlacklist>().le(TokenBlacklist::getExpiresAt, now));
        if (deleted > 0) {
            log.info("已清理过期黑名单 Token 数量: {}", deleted);
        }
    }
}
