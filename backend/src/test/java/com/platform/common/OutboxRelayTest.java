package com.platform.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** A real Kafka broker inside the test, with the relay switched on. */
@EmbeddedKafka(topics = "tenant.events", partitions = 3, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@TestPropertySource(properties = "platform.relay.enabled=true")
@DirtiesContext
class OutboxRelayTest extends IntegrationTest {
    @Autowired EmbeddedKafkaBroker broker;
    @Autowired Outbox outbox;
    @Autowired TenantTransactions transactions;
    @Autowired JdbcClient jdbc;

    @Test
    void savedEventsArriveInOrderWithTheirTenantAndRolledBackOnesNever() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        TenantContext context = new TenantContext(tenant, null);
        for (int i = 1; i <= 3; i++) {
            int n = i;
            transactions.in(context, () -> {
                outbox.publish(jdbc, "tenant.events", "Step" + n, tenant, tenant, Map.of("n", n));
                return null;
            });
        }
        assertThatThrownBy(() -> transactions.in(context, () -> {
            outbox.publish(jdbc, "tenant.events", "Cancelled", tenant, tenant, Map.of());
            throw new IllegalStateException("the change failed");
        })).isInstanceOf(IllegalStateException.class);

        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(KafkaTestUtils.consumerProps(broker, "test", true), new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            broker.consumeFromAnEmbeddedTopic(consumer, "tenant.events");
            // Other tests leave events behind, and the relay sends those first, so wait for this restaurant's own.
            List<ConsumerRecord<String, String>> mine = new ArrayList<>();
            long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (mine.size() < 3 && System.nanoTime() < end) {
                consumer.poll(Duration.ofMillis(200)).forEach(r -> {
                    if (r.key().equals(tenant.toString())) {
                        mine.add(r);
                    }
                });
            }
            assertThat(mine).extracting(r -> header(r, "type")).containsExactly("Step1", "Step2", "Step3");
            assertThat(mine).allMatch(r -> header(r, "tenant-id").equals(tenant.toString()) && !header(r, "event-id").isBlank());
        }
    }

    @Test
    void anEventOutsideATransactionIsAProgrammingMistake() {
        assertThatThrownBy(() -> outbox.publish(jdbc, "tenant.events", "Loose", null, UUID.randomUUID(), Map.of())).isInstanceOf(IllegalStateException.class);
    }

    private static String header(ConsumerRecord<String, String> r, String name) {
        return new String(r.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
