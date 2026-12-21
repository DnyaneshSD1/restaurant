package com.platform.notification;

import com.platform.common.security.Actor;
import com.platform.common.security.RateLimiter;
import com.platform.common.security.RevokedSessions;
import com.platform.common.security.Secrets;
import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

/**
 * The live-update socket. A browser cannot send headers when it opens a WebSocket, so it first gets a one-time
 * ticket through the API, where cookies and the CSRF check apply, and opens the socket with that. A connection
 * lasts at most ten minutes, then the client gets a new ticket, so changed permissions and ended sessions take
 * effect. Nothing is read from the client; messages only say what changed.
 */
@Component
public class LiveSocket extends TextWebSocketHandler {
    static final Duration TICKET = Duration.ofSeconds(30);
    static final Duration MOST = Duration.ofMinutes(10);
    /** Sent when a connection is closed to make the client fetch a new ticket. */
    static final CloseStatus RENEW = new CloseStatus(4000, "renew");
    static final CloseStatus ENDED = new CloseStatus(4401, "signed out");

    private final LiveHub hub;
    private final StringRedisTemplate redis;
    private final RevokedSessions revoked;
    private final RateLimiter limits;
    private final ObjectMapper json;

    LiveSocket(LiveHub hub, StringRedisTemplate redis, RevokedSessions revoked, RateLimiter limits, ObjectMapper json) {
        this.hub = hub;
        this.redis = redis;
        this.revoked = revoked;
        this.limits = limits;
        this.json = json;
    }

    /** Only signed-in staff and customers. Kept for half a minute and usable once. */
    public String ticket(Actor actor) {
        if (actor.kind() != Actor.Kind.STAFF && actor.kind() != Actor.Kind.CUSTOMER) {
            throw new org.springframework.security.access.AccessDeniedException("Live updates are for staff and customers");
        }
        limits.check("live", actor.userId().toString(), 60, Duration.ofMinutes(10));
        String ticket = Secrets.token();
        redis.opsForValue().set(key(ticket), json.writeValueAsString(actor), TICKET);
        return ticket;
    }

    private static String key(String ticket) {
        return "live:ticket:" + HexFormat.of().formatHex(Secrets.sha256(ticket));
    }

    Actor redeem(String ticket) {
        if (ticket == null || ticket.length() > 64) {
            return null;
        }
        String saved = redis.opsForValue().getAndDelete(key(ticket));
        return saved == null ? null : json.readValue(saved, Actor.class);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Actor actor = (Actor) session.getAttributes().get("actor");
        hub.add(new LiveHub.Connection(new ConcurrentWebSocketSessionDecorator(session, 5_000, 256 * 1024), actor, System.currentTimeMillis()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // Clients may send anything to keep the line open; it is not read.
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        hub.remove(session);
    }

    /** Ends connections that are too old or whose sign-in has ended, and pings the rest so proxies keep them open. */
    @Scheduled(fixedDelay = 15_000)
    void sweep() {
        long now = System.currentTimeMillis();
        for (LiveHub.Connection c : hub.connections()) {
            CloseStatus why = revoked.contains(c.actor().sessionId()) ? ENDED : now - c.openedAt() > MOST.toMillis() ? RENEW : null;
            if (why != null) {
                try {
                    c.socket().close(why);
                } catch (Exception ignored) {
                    // already gone
                }
                hub.remove(c.socket());
            } else {
                try {
                    c.socket().sendMessage(new org.springframework.web.socket.PingMessage());
                } catch (Exception e) {
                    hub.remove(c.socket()); // the phone went away without saying so
                }
            }
        }
    }

    @Configuration
    @EnableWebSocket
    static class Wiring implements WebSocketConfigurer {
        private final LiveSocket socket;
        private final String origin;

        Wiring(LiveSocket socket, @Value("${platform.public-origin}") String origin) {
            this.socket = socket;
            this.origin = origin;
        }

        @Override
        public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
            registry.addHandler(socket, "/api/v1/live").setAllowedOrigins(origin).addInterceptors(new HandshakeInterceptor() {
                @Override
                public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Map<String, Object> attributes) {
                    URI uri = request.getURI();
                    Actor actor = socket.redeem(UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst("ticket"));
                    if (actor == null) {
                        response.setStatusCode(org.springframework.http.HttpStatus.FORBIDDEN);
                        return false;
                    }
                    attributes.put("actor", actor);
                    return true;
                }

                @Override
                public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception exception) {
                    // nothing to do
                }
            });
        }
    }
}
