package com.logapriya.redirectx.analytics;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

import com.logapriya.redirectx.common.AppProperties;

/**
 * Kafka wiring, active only with ANALYTICS_TRANSPORT=kafka. Retries transient failures with
 * exponential backoff (3 retries), then publishes the record to "{topic}.DLT". Poison messages
 * (InvalidEventException, FK violations for unknown links) skip retries and go straight to the DLT.
 */
@Configuration
@ConditionalOnProperty(name = "app.analytics.transport", havingValue = "kafka")
public class KafkaAnalyticsConfig {

    @Bean
    NewTopic clickTopic(AppProperties props) {
        return TopicBuilder.name(props.analytics().topic()).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic clickDeadLetterTopic(AppProperties props) {
        return TopicBuilder.name(props.analytics().topic() + ".DLT").partitions(1).replicas(1).build();
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", -1));
        var backOff = new ExponentialBackOff(500, 2.0);
        backOff.setMaxAttempts(3);
        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(InvalidEventException.class, DataIntegrityViolationException.class);
        return handler;
    }
}
