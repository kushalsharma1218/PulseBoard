package io.pulseboard.results;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.apache.kafka.clients.admin.NewTopic;

@Configuration
public class KafkaTopics {

    @Bean
    NewTopic checkResultsTopic(@Value("${pulseboard.kafka.partitions:6}") int partitions,
                               @Value("${pulseboard.kafka.replicas:1}") int replicas) {
        return TopicBuilder.name(ResultPublisher.TOPIC).partitions(partitions).replicas(replicas).build();
    }
}
