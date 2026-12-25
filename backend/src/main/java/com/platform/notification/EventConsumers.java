package com.platform.notification;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads order and bill events from Kafka twice, in two groups. "live" passes a short message to open screens.
 * "notices" stores in-app notices for the people the event names. Kafka may deliver an event twice: a live
 * message then causes one extra refresh, and a notice is stored once.
 */
@Component
class EventConsumers {
    private static final Logger log = LoggerFactory.getLogger(EventConsumers.class);
    private static final Set<String> ORDER_WATCHERS = Set.of("order.view", "kitchen.view");
    private static final Set<String> BILL_WATCHERS = Set.of("bill.view", "bill.create", "order.view");

    private final LiveHub hub;
    private final Notices notices;
    private final ObjectMapper json;

    EventConsumers(LiveHub hub, Notices notices, ObjectMapper json) {
        this.hub = hub;
        this.notices = notices;
        this.json = json;
    }

    @KafkaListener(id = "live", topics = {"order.events", "billing.events"}, autoStartup = "${platform.consumers.enabled:true}")
    void live(ConsumerRecord<String, String> record) {
        UUID tenant = uuid(header(record, "tenant-id"));
        if (tenant == null) {
            return;
        }
        Map<String, Object> payload = json.readValue(record.value(), new TypeReference<>() {});
        boolean bill = "billing.events".equals(record.topic());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", bill ? "bill" : "order");
        body.put("event", header(record, "type"));
        for (String field : List.of("orderId", "billId", "branchId", "status", "tableSessionId")) {
            if (payload.get(field) != null) {
                body.put(field, payload.get(field));
            }
        }
        UUID customer = uuid((String) payload.get("customerUserId"));
        hub.toStaff(tenant, uuid((String) payload.get("branchId")), bill ? BILL_WATCHERS : ORDER_WATCHERS, customer == null ? Set.of() : Set.of(customer), body);
    }

    @KafkaListener(id = "notices", topics = {"order.events", "billing.events", "inventory.events", "integration.events"}, autoStartup = "${platform.consumers.enabled:true}")
    void notices(ConsumerRecord<String, String> record) {
        UUID tenant = uuid(header(record, "tenant-id"));
        UUID event = uuid(header(record, "event-id"));
        Map<String, Object> payload = json.readValue(record.value(), new TypeReference<>() {});
        if (tenant == null || event == null || !(payload.get("notice") instanceof Map<?, ?> notice)) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (notice.get("data") instanceof Map<?, ?> d) {
            d.forEach((k, v) -> data.put(String.valueOf(k), v));
        }
        for (String field : List.of("orderId", "branchId")) {
            if (payload.get(field) != null) {
                data.put(field, payload.get(field));
            }
        }
        List<UUID> users = ((Collection<?>) notice.get("users")).stream().map(u -> UUID.fromString(u.toString())).toList();
        notices.store("notices", tenant, event, (String) notice.get("template"), users, data);
        log.debug("Stored notice {} for {} people", notice.get("template"), users.size());
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    private static UUID uuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }
}
