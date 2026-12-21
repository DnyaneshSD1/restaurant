package com.platform.common.security;

import java.util.Collection;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Ends access tokens before they expire. PostgreSQL holds the lasting record on user_session; this only
 * covers the minutes in which an already issued token would still be accepted.
 */
@Component
public class RevokedSessions {
    private static final Logger log = LoggerFactory.getLogger(RevokedSessions.class);
    private final StringRedisTemplate redis;

    RevokedSessions(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void add(Collection<UUID> sessionIds) {
        sessionIds.forEach(id -> redis.opsForValue().set("revoked:" + id, "1", AccessTokens.LIFETIME.plusMinutes(1)));
    }

    /** If Redis is down, tokens still work until they expire, so restaurants keep trading. */
    public boolean contains(UUID sessionId) {
        try {
            return Boolean.TRUE.equals(redis.hasKey("revoked:" + sessionId));
        } catch (DataAccessException e) {
            log.warn("Cannot check for revoked sessions", e);
            return false;
        }
    }
}
