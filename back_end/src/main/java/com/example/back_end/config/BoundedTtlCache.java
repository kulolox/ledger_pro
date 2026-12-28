package com.example.back_end.config;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.cache.Cache;
import org.springframework.cache.support.SimpleValueWrapper;

/**
 * 零外部依赖的有界 TTL 进程内缓存，替代无界的 ConcurrentMapCache，防止无 Redis 部署下内存持续增长。
 */
public class BoundedTtlCache implements Cache {

    private record Entry(Object value, long expireAtMillis) {
        boolean isExpired(long now) {
            return now > expireAtMillis;
        }
    }

    private final String name;
    private final long ttlMillis;
    private final int maxSize;
    private final ConcurrentHashMap<Object, Entry> store = new ConcurrentHashMap<>();

    public BoundedTtlCache(String name, Duration ttl, int maxSize) {
        this.name = name;
        this.ttlMillis = ttl.toMillis();
        this.maxSize = maxSize;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Object getNativeCache() {
        return store;
    }

    @Override
    public ValueWrapper get(Object key) {
        Entry entry = store.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.isExpired(System.currentTimeMillis())) {
            store.remove(key, entry);
            return null;
        }
        return new SimpleValueWrapper(entry.value());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Class<T> type) {
        ValueWrapper wrapper = get(key);
        if (wrapper == null) {
            return null;
        }
        Object value = wrapper.get();
        if (type != null && value != null && !type.isInstance(value)) {
            throw new IllegalStateException("Cached value is not of required type [" + type.getName() + "]: " + value);
        }
        return (T) value;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Callable<T> valueLoader) {
        ValueWrapper existing = get(key);
        if (existing != null) {
            return (T) existing.get();
        }
        try {
            T value = valueLoader.call();
            put(key, value);
            return value;
        } catch (Exception ex) {
            throw new ValueRetrievalException(key, valueLoader, ex);
        }
    }

    @Override
    public void put(Object key, Object value) {
        long now = System.currentTimeMillis();
        if (store.size() >= maxSize) {
            evictExpired(now);
            if (store.size() >= maxSize) {
                // 超出上限时按批清理约 1/4 旧条目，保持 O(1) 均摊写入
                int toRemove = Math.max(1, maxSize / 4);
                var it = store.keySet().iterator();
                while (it.hasNext() && toRemove-- > 0) {
                    it.next();
                    it.remove();
                }
            }
        }
        store.put(key, new Entry(value, now + ttlMillis));
    }

    @Override
    public void evict(Object key) {
        store.remove(key);
    }

    @Override
    public void clear() {
        store.clear();
    }

    public void evictExpired(long now) {
        for (Map.Entry<Object, Entry> e : store.entrySet()) {
            if (e.getValue().isExpired(now)) {
                store.remove(e.getKey(), e.getValue());
            }
        }
    }
}
