package com.example.back_end.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

// 设置 REDIS_HOST 环境变量才装配 Redis Bean；未设置则整个 Redis 栈缺失，依赖 @ConditionalOnExpression 的降级实现生效
@Configuration
@ConditionalOnExpression("!'${REDIS_HOST:}'.isEmpty()")
public class RedisAutoDetectConfig {

    // 优先读取当前 Profile 的 spring.data.redis.host（dev 走 DEV_REDIS_HOST:127.0.0.1，prod 走 REDIS_HOST:redis）
    @Value("${spring.data.redis.host:${REDIS_HOST:}}")
    private String host;

    @Value("${spring.data.redis.port:${REDIS_PORT:6379}}")
    private int port;

    @Value("${spring.data.redis.password:${REDIS_PASSWORD:}}")
    private String password;

    @Bean
    public RedisConnectionFactory redisConnectionFactory() {
        RedisStandaloneConfiguration standalone = new RedisStandaloneConfiguration(host, port);
        if (password != null && !password.isBlank()) {
            standalone.setPassword(password);
        }
        LettuceClientConfiguration clientConfig = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(3))
                .shutdownTimeout(Duration.ofMillis(200))
                .build();
        return new LettuceConnectionFactory(standalone, clientConfig);
    }

    @Bean
    public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory factory) {
        return new StringRedisTemplate(factory);
    }
}
