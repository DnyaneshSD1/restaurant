package com.platform.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** The whole path: outbox, relay, a real Kafka broker, the consumers, Redis and a real WebSocket. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"platform.relay.enabled=true", "platform.consumers.enabled=true", "platform.messages.enabled=false", "platform.relay.delay-ms=100"})
@EmbeddedKafka(topics = {"order.events", "billing.events", "inventory.events", "integration.events"}, partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext
class LiveTest extends ShopTest {
    @LocalServerPort int port;
    @Autowired LiveSocket live;
    @Autowired LiveHub hub;
    @Autowired Notices notices;
    private String dal;
    private String table;

    static final class Screen extends TextWebSocketHandler {
        final BlockingQueue<String> got = new LinkedBlockingQueue<>();
        volatile CloseStatus closed;

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            got.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed = status;
        }

        /** The next message containing the text, within the time; others are skipped. */
        String next(String containing, int seconds) throws InterruptedException {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < end) {
                String m = got.poll(200, TimeUnit.MILLISECONDS);
                if (m != null && m.contains(containing)) {
                    return m;
                }
            }
            return null;
        }
    }

    @BeforeEach
    void setTheScene() {
        dal = dish(category("Mains"), "Dal", 18000);
        table = table("T1");
    }

    private Screen open(Caller c) throws Exception {
        return open(c.post("/live/tickets", null).ok().text("$.data.ticket"));
    }

    private Screen open(String ticket) throws Exception {
        Screen s = new Screen();
        new StandardWebSocketClient().execute(s, new WebSocketHttpHeaders(), URI.create("ws://localhost:" + port + "/api/v1/live?ticket=" + ticket)).get(5, TimeUnit.SECONDS);
        return s;
    }

    @Test
    void anOrderReachesItsBranchAndItsGuestAndNobodyElse() throws Exception {
        Caller waiter = signedIn(employee("WAITER", branch));
        Screen kitchen = open(signedIn(employee("CHEF", branch)));
        Screen elsewhere = open(signedIn(employee("CHEF", newBranch("Koramangala", "OPEN"))));
        Screen stranger = open(signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER")));
        String code = qr(Map.of("tableId", table));
        Caller guest = guest();
        Screen guestScreen = open(guest);
        Screen otherGuest = open(guest());
        String session = guest.post("/qr/" + code + "/sessions", null).ok().text("$.data.sessionId");
        String id = order(guest, Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableSessionId", session, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)))).ok().text("$.data.id");
        assertThat(kitchen.next(id, 20)).contains("\"type\":\"order\"", "\"event\":\"OrderPlaced\"").doesNotContain("Dal");
        assertThat(guestScreen.next(id, 10)).contains("OrderPlaced");
        move(waiter, id, "CONFIRMED", null, 0).ok();
        assertThat(guestScreen.next("OrderConfirmed", 10)).contains(id);
        assertThat(elsewhere.next(id, 2)).isNull();
        assertThat(stranger.next(id, 1)).isNull();
        assertThat(otherGuest.next(id, 1)).isNull();
    }

    @Test
    void theWaiterIsToldTheFoodIsReadyAndTheNoticeIsKept() throws Exception {
        Person waiterPerson = employee("WAITER", branch);
        Caller waiter = signedIn(waiterPerson);
        Caller chef = signedIn(employee("CHEF", branch));
        Screen screen = open(waiter);
        String id = order(waiter, dineIn(table, dal, 1)).ok().text("$.data.id");
        move(chef, id, "ACCEPTED", null, 1).ok();
        move(chef, id, "PREPARING", null, 2).ok();
        move(chef, id, "READY", null, 3).ok();
        String notice = screen.next("\"type\":\"notice\"", 20);
        assertThat(notice).contains("Order ready", "Table T1: order", "is ready to serve", id);
        waiter.get("/me/notifications?unread=true").ok().is("$.data.length()", 1).is("$.data[0].kind", "order.ready").is("$.data[0].orderId", id);
        waiter.post("/me/notifications/read-all", null).ok();
        waiter.get("/me/notifications?unread=true").ok().is("$.data.length()", 0);
        waiter.get("/me/notifications").ok().is("$.data.length()", 1);
        chef.get("/me/notifications").ok().is("$.data.length()", 0);
    }

    @Test
    void aRepeatedEventMakesOneNotice() {
        UUID event = UUID.randomUUID();
        Person p = employee("WAITER", branch);
        for (int i = 0; i < 3; i++) {
            notices.store("notices", tenant, event, "order.ready", List.of(p.id()), Map.of("place", "Table T1", "number", "1"));
        }
        assertThat(owner.sql("SELECT count(*) FROM notification WHERE event_id = ?").param(event).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anIdleScreenIsPingedAndStaysOpen() throws Exception {
        int before = hub.connections().size();
        Screen screen = open(signedIn(employee("WAITER", branch)));
        live.sweep(); // pings every open screen; the client answers by itself
        live.sweep();
        Thread.sleep(300);
        assertThat(screen.closed).isNull();
        assertThat(hub.connections()).hasSize(before + 1);
    }

    @Test
    void aTicketWorksOnceAndASignedOutScreenIsClosed() throws Exception {
        Caller waiter = signedIn(employee("WAITER", branch));
        String ticket = waiter.post("/live/tickets", null).ok().text("$.data.ticket");
        Screen first = open(ticket);
        assertThatThrownBy(() -> open(ticket)).hasMessageContaining("403");
        assertThatThrownBy(() -> open("made-up")).hasMessageContaining("403");
        browser().post("/live/tickets", null).refused(401, "UNAUTHENTICATED");
        waiter.post("/auth/sign-out", null).ok();
        live.sweep();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (first.closed == null && System.nanoTime() < end) {
            Thread.sleep(50);
        }
        assertThat(first.closed).isNotNull();
        assertThat(first.closed.getCode()).isEqualTo(4401);
    }
}
