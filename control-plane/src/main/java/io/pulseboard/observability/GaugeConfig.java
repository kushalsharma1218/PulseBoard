package io.pulseboard.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.pulseboard.status.StatusStreams;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** Point-in-time gauges, evaluated at scrape time. A failing source reports NaN rather than breaking the scrape. */
@Configuration
public class GaugeConfig {

    @Bean
    Object outboxGauges(MeterRegistry registry, JdbcTemplate jdbc) {
        for (String status : new String[] {"PENDING", "FAILED"}) {
            Gauge.builder("pulseboard.outbox.rows", () -> count(jdbc, status))
                    .description("alert_outbox rows by status (FAILED = dead-lettered, needs attention)")
                    .tag("status", status.toLowerCase()).register(registry);
        }
        return new Object();
    }

    @Bean
    Object statusGauges(MeterRegistry registry, StatusStreams streams) {
        Gauge.builder("pulseboard.status.subscribers", streams, StatusStreams::totalSubscribers)
                .description("live SSE connections on this instance").register(registry);
        return new Object();
    }

    private static double count(JdbcTemplate jdbc, String status) {
        try {
            Long n = jdbc.queryForObject("SELECT count(*) FROM alert_outbox WHERE status = ?", Long.class, status);
            return n == null ? Double.NaN : n;
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
