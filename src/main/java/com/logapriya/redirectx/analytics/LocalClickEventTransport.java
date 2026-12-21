package com.logapriya.redirectx.analytics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    public Result publish(List<Message> batch) {
        Map<Long, String> failed = new HashMap<>();
        List<Message> valid = new ArrayList<>();
        List<ClickEvent> events = new ArrayList<>();
        for (Message m : batch) {
            try {
                events.add(codec.decode(m.payload()));
                valid.add(m);
            } catch (InvalidEventException e) {
                failed.put(m.id(), e.getMessage());
            }
        }
        Set<Long> delivered = new HashSet<>();
        try {
            aggregator.applyBatch(events);
            valid.forEach(m -> delivered.add(m.id()));
        } catch (RuntimeException batchFailure) {
            // Isolate the bad event (e.g. unknown link id) so it does not block the rest
            for (int i = 0; i < valid.size(); i++) {
                try {
                    aggregator.applyBatch(List.of(events.get(i)));
                    delivered.add(valid.get(i).id());
                } catch (RuntimeException e) {
                    failed.put(valid.get(i).id(), e.getMessage());
                }
            }
        }
        return new Result(delivered, failed);
    }
}
