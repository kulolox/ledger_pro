package com.example.back_end.service;

import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 按 (userId, bookId) 维护单调递增缓存版本号，实现 O(1) 精确缓存失效。
 * 替代 10 页循环 DEL 与 cache.clear() 全租户核爆，同时覆盖流水列表与统计报表缓存。
 */
@Service
@Slf4j
public class BookCacheVersionService {

    private static final String KEY_PREFIX = "book:cache:ver:";
    private static final Duration VERSION_TTL = Duration.ofDays(7);

    private final StringRedisTemplate redis;
    private final ConcurrentHashMap<String, AtomicLong> localVersions = new ConcurrentHashMap<>();

    @Autowired
    public BookCacheVersionService(@Autowired(required = false) StringRedisTemplate redis) {
        this.redis = redis;
    }

    public BookCacheVersionService() {
        this(null);
    }

    public long getVersion(Long userId, Long bookId) {
        String key = buildKey(userId, bookId);
        if (redis != null) {
            try {
                String raw = redis.opsForValue().get(key);
                return raw != null ? Long.parseLong(raw) : 1L;
            } catch (Exception e) {
                log.warn("读取账本缓存版本号失败，降级使用本地版本 key={}", key, e);
            }
        }
        return localVersions.computeIfAbsent(key, k -> new AtomicLong(1L)).get();
    }

    public long bump(Long userId, Long bookId) {
        if (userId == null || bookId == null) {
            return 1L;
        }
        String key = buildKey(userId, bookId);
        if (redis != null) {
            try {
                Long next = redis.opsForValue().increment(key);
                redis.expire(key, VERSION_TTL);
                return next != null ? next : 1L;
            } catch (Exception e) {
                log.warn("递增账本缓存版本号失败，降级使用本地版本 key={}", key, e);
            }
        }
        return localVersions.computeIfAbsent(key, k -> new AtomicLong(1L)).incrementAndGet();
    }

    public void bumpAll(Long userId, Collection<Long> bookIds) {
        if (userId == null || bookIds == null || bookIds.isEmpty()) {
            return;
        }
        for (Long bookId : bookIds) {
            bump(userId, bookId);
        }
    }

    private String buildKey(Long userId, Long bookId) {
        return KEY_PREFIX + userId + ":" + bookId;
    }
}
