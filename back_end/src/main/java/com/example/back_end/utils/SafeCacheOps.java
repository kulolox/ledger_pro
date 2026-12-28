package com.example.back_end.utils;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

/**
 * 容错缓存操作工具（Fail-Open）：
 * 任何 Redis 网络抖动、宕机或反序列化异常均只记录告警并自动回源数据库，绝不拖垮业务接口。
 */
@Slf4j
public final class SafeCacheOps {

    private SafeCacheOps() {}

    public static <T> T get(CacheManager cacheManager, String cacheName, Object key, Class<T> type) {
        if (cacheManager == null || key == null) {
            return null;
        }
        try {
            Cache cache = cacheManager.getCache(cacheName);
            return cache != null ? cache.get(key, type) : null;
        } catch (Exception e) {
            log.warn("缓存读取失败，自动回源数据库 cache={} key={}", cacheName, key, e);
            return null;
        }
    }

    public static void put(CacheManager cacheManager, String cacheName, Object key, Object value) {
        if (cacheManager == null || key == null || value == null) {
            return;
        }
        try {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.put(key, value);
            }
        } catch (Exception e) {
            log.warn("缓存写入失败，忽略本次缓存 cache={} key={}", cacheName, key, e);
        }
    }

    public static void evict(CacheManager cacheManager, String cacheName, Object key) {
        if (cacheManager == null || key == null) {
            return;
        }
        try {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.evict(key);
            }
        } catch (Exception e) {
            log.warn("缓存驱逐失败 cache={} key={}", cacheName, key, e);
        }
    }
}
