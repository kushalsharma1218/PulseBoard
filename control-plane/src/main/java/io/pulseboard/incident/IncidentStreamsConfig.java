package io.pulseboard.incident;

import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.errors.LogAndContinueExceptionHandler;
import org.apache.kafka.streams.kstream.KStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.annotation.KafkaStreamsDefaultConfiguration;
import org.springframework.kafka.config.KafkaStreamsConfiguration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@EnableConfigurationProperties(IncidentProperties.class)
public class IncidentStreamsConfig {

    @Bean
    NewTopic incidentEventsTopic(@Value("${pulseboard.kafka.partitions:6}") int partitions,
                                 @Value("${pulseboard.kafka.replicas:1}") int replicas) {
        return TopicBuilder.name(IncidentTopology.OUTPUT).partitions(partitions).replicas(replicas).build();
    }

    /** The streams runtime is separate so tests/other deployments can switch it off with one property. */
    @Configuration
    @EnableKafkaStreams
    @ConditionalOnProperty(name = "pulseboard.incidents.enabled", havingValue = "true", matchIfMissing = true)
    static class Runtime {

        @Bean(name = KafkaStreamsDefaultConfiguration.DEFAULT_STREAMS_CONFIG_BEAN_NAME)
        KafkaStreamsConfiguration streamsConfig(
                @Value("${spring.kafka.bootstrap-servers}") String bootstrap,
                @Value("${pulseboard.incidents.state-dir:${java.io.tmpdir}/pulseboard-streams}") String stateDir) {
            return new KafkaStreamsConfiguration(Map.of(
                    StreamsConfig.APPLICATION_ID_CONFIG, "pulseboard-incidents",
                    StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                    StreamsConfig.STATE_DIR_CONFIG, stateDir,
                    StreamsConfig.NUM_STREAM_THREADS_CONFIG, 1,
                    StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, 500,
                    StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0,
                    StreamsConfig.DEFAULT_DESERIALIZATION_EXCEPTION_HANDLER_CLASS_CONFIG,
                    LogAndContinueExceptionHandler.class));
        }

        @Bean
        KStream<String, IncidentEvent> incidentStream(StreamsBuilder builder, IncidentProperties props) {
            return IncidentTopology.build(builder, props);
        }
    }
}
