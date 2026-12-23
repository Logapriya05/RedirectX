package com.logapriya.redirectx.analytics;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.util.backoff.ExponentialBackOff;

import io.micrometer.core.instrument.MeterRegistry;

import com.logapriya.redirectx.common.AppProperties;

/**
 * Kafka wiring, active only with ANALYTICS_TRANSPORT=kafka. Retries transient failures with
 * exponential backoff (3 retries), then publishes the record to "{topic}.DLT". Poison messages
 * (InvalidEventException, FK violations for unknown links) skip retries and go straight to the DLT.
 * Metrics: redirectx.kafka.retries, redirectx.kafka.dead_lettered{exception}; consumer lag comes from
 * the Kafka client metrics Boot binds (kafka_consumer_fetch_manager_records_lag_max).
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
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, MeterRegistry metrics) {
        var dlt = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", -1));
        var backOff = new ExponentialBackOff(500, 2.0);
        backOff.setMaxAttempts(3);
        var retries = metrics.counter("redirectx.kafka.retries");
        var handler = new DefaultErrorHandler((record, ex) -> {
            Throwable root = rootCause(ex);
            metrics.counter("redirectx.kafka.dead_lettered", "exception", root.getClass().getSimpleName()).increment();
            dlt.accept(record, ex);
        }, backOff);
        handler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                retries.increment();
            }

            @Override // batch-level failures (fallback handler) report here, not per record
            public void failedDelivery(ConsumerRecords<?, ?> records, Exception ex, int deliveryAttempt) {
                retries.increment();
            }
        });
        handler.addNotRetryableExceptions(InvalidEventException.class, DataIntegrityViolationException.class);
        return handler;
    }

    /** Skips Spring Kafka's wrappers (ListenerExecutionFailedException, BatchListenerFailedException) to tag by the real cause. */
    static Throwable rootCause(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getClass().getName().startsWith("org.springframework.kafka.")) t = t.getCause();
        return t;
    }
}
