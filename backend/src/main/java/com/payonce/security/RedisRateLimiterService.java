package com.payonce.security;

import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
public class RedisRateLimiterService {
    private final StringRedisTemplate redis;
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> script;

    private static final String LUA = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local refill_per_ms = tonumber(ARGV[2])
            local ttl_sec = tonumber(ARGV[3])
            local t = redis.call('TIME')
            local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            local data = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(data[1])
            local ts = tonumber(data[2])
            if tokens == nil or ts == nil then
                tokens = capacity
                ts = now_ms
            else
                local elapsed = math.max(0, now_ms - ts)
                tokens = math.min(capacity, tokens + elapsed * refill_per_ms)
                ts = now_ms
            end
            local allowed = 0
            local retry_sec = 0
            if tokens >= 1 then
                tokens = tokens - 1
                allowed = 1
            else
                local needed = 1 - tokens
                retry_sec = math.ceil(needed / (refill_per_ms * 1000))
                if retry_sec < 1 then retry_sec = 1 end
            end
            redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(ts))
            redis.call('EXPIRE', key, ttl_sec)
            return {allowed, capacity, math.floor(tokens), retry_sec}
            """;

    public RedisRateLimiterService(StringRedisTemplate redis) {
        this.redis = redis;
        this.script = new DefaultRedisScript<>();
        this.script.setScriptText(LUA);
        this.script.setResultType(List.class);
    }

    public record RateLimitDecision(boolean allowed, long limit, long remaining, long retryAfterSeconds, String policy) {}

    public RateLimitDecision check(String policy, String keySuffix, int limitPerMinute) {
        String key = "rl:" + policy + ":" + keySuffix;
        double refillPerMs = limitPerMinute / 60000.0;
        @SuppressWarnings("unchecked")
        List<Long> res = (List<Long>) redis.execute(script, List.of(key),
                String.valueOf(limitPerMinute), String.valueOf(refillPerMs), "120");
        if (res == null || res.size() < 4) {
            throw new IllegalStateException("Unexpected Redis rate-limit response");
        }
        return new RateLimitDecision(res.get(0) == 1L, res.get(1), res.get(2), res.get(3), policy);
    }
}
