package com.logapriya.redirectx.analytics;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumer group "redirectx-analytics". Offsets are committed after the listener returns
 * (enable-auto-commit=false, AckMode BATCH), so a crash before commit means redelivery; the
 * aggregator's event_id dedup makes that safe.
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

    @KafkaListener(topics = "${app.analytics.topic}")
    public void onMessage(ConsumerRecord<String, String> record) {
        aggregator.apply(codec.decode(record.value()));
    }
}
