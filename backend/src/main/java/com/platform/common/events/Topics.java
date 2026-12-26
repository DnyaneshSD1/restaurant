package com.platform.common.events;

import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Every topic the platform uses, with its dead-letter topic. Locally infra/kafka/create-topics.sh makes them; on Amazon
 * MSK Serverless, which never creates topics on demand, the API declares them at start-up (the aws profile turns this on).
 * Replication is left to the cluster's default.
 */
@Configuration
@ConditionalOnProperty(name = "platform.kafka.create-topics", havingValue = "true")
class Topics {
    static final List<String> NAMES = List.of("tenant.events", "subscription.events", "menu.events", "order.events", "billing.events", "payment.events",
            "inventory.events", "delivery.events", "integration.events", "notification.commands");

    @Bean
    KafkaAdmin.NewTopics platformTopics(@Value("${platform.kafka.partitions:6}") int partitions) {
        List<NewTopic> topics = new ArrayList<>();
        for (String name : NAMES) {
            topics.add(TopicBuilder.name(name).partitions(partitions).build());
            topics.add(TopicBuilder.name(name + ".dead").partitions(1).build());
        }
        return new KafkaAdmin.NewTopics(topics.toArray(NewTopic[]::new));
    }
}
