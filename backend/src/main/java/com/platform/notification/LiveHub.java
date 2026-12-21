package com.platform.notification;

import com.platform.common.security.Actor;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends live messages to the right open screens on every server. A message goes through Redis, so each server
 * hears it and passes it to its own connections. Who may hear it is decided here, from the connection's actor.
 */
@Component
public class LiveHub {
    private static final Logger log = LoggerFactory.getLogger(LiveHub.class);
    static final String CHANNEL = "live";

    /** For staff of one restaurant who hold one of the permissions, at that branch; and for the named people. */
    record Envelope(UUID tenantId, UUID branchId, Set<UUID> users, Set<String> permissions, Map<String, Object> body) {}

    record Connection(WebSocketSession socket, Actor actor, long openedAt) {}

    private final Map<String, Connection> open = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    LiveHub(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    public void toStaff(UUID tenantId, UUID branchId, Set<String> permissions, Set<UUID> alsoUsers, Map<String, Object> body) {
        send(new Envelope(tenantId, branchId, alsoUsers, permissions, body));
    }

    public void toUsers(Collection<UUID> users, Map<String, Object> body) {
        send(new Envelope(null, null, Set.copyOf(users), Set.of(), body));
    }

    private void send(Envelope e) {
        try {
            redis.convertAndSend(CHANNEL, json.writeValueAsString(e));
        } catch (RuntimeException failed) {
            log.warn("A live message was lost; screens catch up when they next refresh: {}", failed.toString());
        }
    }

    void add(Connection c) {
        open.put(c.socket().getId(), c);
    }

    void remove(WebSocketSession socket) {
        open.remove(socket.getId());
    }

    Collection<Connection> connections() {
        return List.copyOf(open.values());
    }

    void deliver(String raw) {
        Envelope e = json.readValue(raw, Envelope.class);
        TextMessage text = new TextMessage(json.writeValueAsString(e.body()));
        for (Connection c : open.values()) {
            if (hears(c.actor(), e)) {
                try {
                    c.socket().sendMessage(text);
                } catch (Exception failed) {
                    remove(c.socket());
                }
            }
        }
    }

    static boolean hears(Actor a, Envelope e) {
        if (e.users() != null && e.users().contains(a.userId())) {
            return true;
        }
        return e.tenantId() != null && a.kind() == Actor.Kind.STAFF && e.tenantId().equals(a.tenantId())
                && (e.branchId() == null || a.worksAt(e.branchId())) && e.permissions().stream().anyMatch(a::can);
    }

    @Configuration
    static class Wiring {
        @Bean
        RedisMessageListenerContainer liveListener(RedisConnectionFactory redis, LiveHub hub) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer();
            container.setConnectionFactory(redis);
            container.addMessageListener((message, pattern) -> {
                try {
                    hub.deliver(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8));
                } catch (RuntimeException e) {
                    log.warn("A live message could not be read: {}", e.toString());
                }
            }, new ChannelTopic(CHANNEL));
            return container;
        }
    }
}
