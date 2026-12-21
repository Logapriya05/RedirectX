package com.logapriya.redirectx.analytics;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Broker-less adapter for low-memory machines: the outbox publisher hands events straight to the
 * same idempotent aggregator the Kafka consumer uses. Same outbox guarantees, no Kafka.
 */
@Component
@ConditionalOnProperty(name = "app.analytics.transport", havingValue = "local", matchIfMissing = true)
public class LocalClickEventTransport implements ClickEventTransport {

    private final ClickEventCodec codec;
    private final ClickAggregator aggregator;

    public LocalClickEventTransport(ClickEventCodec codec, ClickAggregator aggregator) {
        this.codec = codec;
        this.aggregator = aggregator;
    }

    @Override
    public void publish(String key, String payload) {
        aggregator.apply(codec.decode(payload));
    }
}
