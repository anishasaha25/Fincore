package com.fincore.fraud;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis sorted set per account: score = event time (ms), member = event id.
 * ZADD, trim and count run as one Lua script, so concurrent consumers see a consistent window.
 */
@Component
@ConditionalOnProperty(name = "fincore.fraud.velocity-store", havingValue = "redis")
public class RedisVelocityStore implements VelocityStore {
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>("""
            redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', '(' .. ARGV[3])
            redis.call('PEXPIRE', KEYS[1], ARGV[4])
            return redis.call('ZCOUNT', KEYS[1], ARGV[3], ARGV[1])
            """, Long.class);

    private final StringRedisTemplate redis;

    public RedisVelocityStore(StringRedisTemplate redis) { this.redis = redis; }

    @Override
    public long recordAndCount(String account, String eventId, Instant at, Duration window) {
        long now = at.toEpochMilli();
        long from = now - window.toMillis();
        Long n = redis.execute(SCRIPT, List.of("fincore:velocity:" + account),
                Long.toString(now), eventId, Long.toString(from), Long.toString(window.toMillis() * 2));
        return n == null ? 0 : n;
    }
}
