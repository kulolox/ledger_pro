package com.example.back_end.config;

import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.RedisSerializer;
import tools.jackson.databind.ObjectMapper;

@Configuration
@Slf4j
public class CacheConfig {

    private static final Duration DEFAULT_TTL = Duration.ofMinutes(30);
    private static final int IN_MEMORY_MAX_SIZE = 2000;

    @Bean
    @ConditionalOnExpression("!'${REDIS_HOST:}'.isEmpty()")
    public CacheManager redisCacheManager(RedisConnectionFactory connectionFactory, ObjectMapper objectMapper) {
        log.info("缓存使用 Redis 实现");

        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(DEFAULT_TTL)
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(RedisSerializer.string()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(
                        new JacksonSerializer(objectMapper)));
        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(config)
                .build();
    }

    @Bean
    @ConditionalOnExpression("'${REDIS_HOST:}'.isEmpty()")
    public CacheManager inMemoryCacheManager() {
        log.info("缓存降级为有界 TTL 进程内内存实现");
        SimpleCacheManager manager = new SimpleCacheManager();
        manager.setCaches(List.of(
                new BoundedTtlCache("transactions", DEFAULT_TTL, IN_MEMORY_MAX_SIZE),
                new BoundedTtlCache("statistics", DEFAULT_TTL, IN_MEMORY_MAX_SIZE),
                new BoundedTtlCache("categories", DEFAULT_TTL, IN_MEMORY_MAX_SIZE),
                new BoundedTtlCache("accounts", DEFAULT_TTL, IN_MEMORY_MAX_SIZE),
                new BoundedTtlCache("ownedBooks", DEFAULT_TTL, IN_MEMORY_MAX_SIZE)));
        return manager;
    }
}
