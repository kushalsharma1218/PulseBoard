package io.pulseboard.status;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
@EnableConfigurationProperties(StatusProperties.class)
public class StatusConfig {

    private static final Logger log = LoggerFactory.getLogger(StatusConfig.class);

    @Bean
    RedisMessageListenerContainer statusListenerContainer(RedisConnectionFactory cf, StatusStreams streams) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(cf);
        container.addMessageListener((message, pattern) -> {
            try {
                streams.onMonitorChanged(UUID.fromString(new String(message.getBody(), StandardCharsets.UTF_8)));
            } catch (RuntimeException e) {
                log.warn("ignoring bad status update message", e);
            }
        }, new ChannelTopic(StatusPublisher.CHANNEL));
        return container;
    }
}
