package com.platform.common.monitoring;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Backlogs and job health as metrics, read every 30 seconds from {@code platform_health()}, which returns counts and
 * ages only. Alarms watch these: events stuck in the outbox, webhooks not processed, summaries or forecasts falling behind.
 * A value of -1 means "not run yet".
 */
@Component
public class PlatformGauges {
    private static final Logger log = LoggerFactory.getLogger(PlatformGauges.class);
    static final Map<String, String> GAUGES = Map.of(
            "outbox_waiting", "Events in the outbox not yet sent to Kafka",
            "outbox_oldest_seconds", "Age of the oldest event not yet sent",
            "webhooks_stuck", "Webhooks received over 5 minutes ago and not processed",
            "notifications_failed_hour", "Notifications that failed in the last hour",
            "provider_tasks_stuck", "Delivery-app tasks waiting over 15 minutes",
            "rollup_lag_seconds", "How far the sales summaries trail live orders",
            "forecast_ok_hours", "Hours since the forecast job last finished well",
            "forecast_last_failed", "1 when the last forecast run failed");
    private final JdbcClient jdbc;
    private final Map<String, AtomicLong> values = new ConcurrentHashMap<>();

    PlatformGauges(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        GAUGES.forEach((name, help) -> {
            AtomicLong value = values.computeIfAbsent(name, k -> new AtomicLong(-1));
            Gauge.builder("platform." + name.replace('_', '.'), value, AtomicLong::get).description(help).register(meters);
        });
    }

    @Scheduled(fixedDelayString = "${platform.monitoring.gauges-ms:30000}", initialDelay = 5000)
    public void refresh() {
        try {
            Map<String, Object> row = jdbc.sql("SELECT * FROM platform_health()").query().singleRow();
            row.forEach((name, v) -> {
                AtomicLong value = values.get(name);
                if (value != null) {
                    value.set(v instanceof Boolean b ? (b ? 1 : 0) : ((Number) v).longValue());
                }
            });
        } catch (RuntimeException e) {
            log.warn("Could not read platform health figures; the gauges keep their last values", e);
        }
    }

    long value(String name) {
        return values.get(name).get();
    }
}
