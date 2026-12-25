package com.platform.support;

import java.util.Map;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

/**
 * A one-node Kafka for end-to-end runs on a machine without Docker. It picks a free port and writes the
 * address to target/kafka-servers.txt; pass that to the API as KAFKA_SERVERS.
 * Run: mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt -Dmdep.includeScope=test
 *      java -cp target/test-classes:target/classes:$(cat target/cp.txt) com.platform.support.LocalKafka
 * CI and compose use the apache/kafka image instead.
 */
public final class LocalKafka {
    private LocalKafka() {}

    public static void main(String[] args) throws Exception {
        EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(1, 1, "order.events", "billing.events", "inventory.events", "integration.events");
        broker.brokerProperties(Map.of("auto.create.topics.enable", "true"));
        broker.afterPropertiesSet();
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/kafka-servers.txt"), broker.getBrokersAsString());
        System.out.println("Kafka ready on " + broker.getBrokersAsString());
        Runtime.getRuntime().addShutdownHook(new Thread(broker::destroy));
        Thread.currentThread().join();
    }
}
