package com.logapriya.redirectx.analytics;

import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.springframework.stereotype.Component;

/**
 * Batch listener, consumer group "redirectx-analytics", one thread per partition (concurrency 3).
 * Offsets are committed after the batch returns, so a crash means redelivery, which the
 * aggregator's event_id dedup makes safe.
 *
 * <p>A bad record is reported with BatchListenerFailedException(index): the error handler commits
 * the records before it, retries/dead-letters that record, and redelivers the rest.
 */
@Component
@ConditionalOnProperty(name = "app.analytics.transport", havingValue = "kafka")
public class KafkaClickConsumer {

    private final ClickEventCodec codec;
    private final ClickAggregator aggregator;

    public KafkaClickConsumer(ClickEventCodec codec, ClickAggregator aggregator) {
        this.codec = codec;
        this.aggregator = aggregator;
    }

    @KafkaListener(topics = "${app.analytics.topic}", batch = "true", concurrency = "3")
    public void onBatch(List<ConsumerRecord<String, String>> records) {
        List<ClickEvent> events = new ArrayList<>(records.size());
        for (int i = 0; i < records.size(); i++) {
            try {
                events.add(codec.decode(records.get(i).value()));
            } catch (InvalidEventException e) {
                if (!events.isEmpty()) aggregator.applyBatch(events); // keep the good prefix
                throw new BatchListenerFailedException(e.getMessage(), e, i);
            }
        }
        try {
            aggregator.applyBatch(events);
        } catch (RuntimeException batchFailure) {
            // Find the record that fails on its own; everything before it is applied (dedup makes re-applying safe)
            for (int i = 0; i < events.size(); i++) {
                try {
                    aggregator.applyBatch(List.of(events.get(i)));
                } catch (RuntimeException e) {
                    throw new BatchListenerFailedException(e.getMessage(), e, i);
                }
            }
        }
    }
}
