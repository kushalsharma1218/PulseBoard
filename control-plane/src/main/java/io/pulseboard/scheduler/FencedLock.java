package io.pulseboard.scheduler;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis lock with fencing tokens.
 *
 * <p>A lock is identified by (resource, slot): the slot is e.g. a scheduling tick, so at most one
 * holder runs per tick. The token comes from a per-resource counter and only ever grows. The
 * protected side effect calls {@link #commit}, which rejects any token not newer than the last
 * committed one, so a holder that stalled past its TTL cannot overwrite a newer holder's result.
 */
@Component
public class FencedLock {

    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 1 then return -1 end
            local t = redis.call('INCR', KEYS[2])
            redis.call('SET', KEYS[1], t, 'PX', ARGV[1])
            return t
            """, Long.class);

    private static final DefaultRedisScript<Long> COMMIT = new DefaultRedisScript<>("""
            local c = redis.call('GET', KEYS[1])
            if c and tonumber(c) >= tonumber(ARGV[1]) then return 0 end
            redis.call('SET', KEYS[1], ARGV[1])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;

    public FencedLock(StringRedisTemplate redis) { this.redis = redis; }

    /** @return the fencing token if the lock was acquired, empty if someone else holds it. */
    public Optional<Long> tryAcquire(String resource, String slot, Duration ttl) {
        Long t = redis.execute(ACQUIRE,
                List.of("lock:" + resource + ":" + slot, "fence:" + resource),
                String.valueOf(ttl.toMillis()));
        return (t == null || t < 0) ? Optional.empty() : Optional.of(t);
    }

    /** @return true if this token is newer than everything committed so far for the resource. */
    public boolean commit(String resource, long token) {
        Long ok = redis.execute(COMMIT, List.of("committed:" + resource), String.valueOf(token));
        return ok != null && ok == 1L;
    }
}
