package io.pulseboard.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableConfigurationProperties({ProbeProperties.class, io.pulseboard.alert.AlertProperties.class})
public class SchedulerConfig {

    /** Separate class so the property switch only turns the timer off, not the beans. */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "pulseboard.scheduler.enabled", havingValue = "true", matchIfMissing = true)
    static class Timer {}
}
