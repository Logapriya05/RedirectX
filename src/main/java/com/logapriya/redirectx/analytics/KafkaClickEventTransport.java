package com.logapriya.redirectx.analytics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.AppProperties;

/**
 * Sends the whole batch asynchronously (the producer pipelines it), then waits for each ack
 * (acks=all, idempotent producer). Key = linkId, so one link's events stay in one partition.
 */
@Component
@ConditionalOnProperty(name = "app.analytics.transport", havingValue = "kafka")
public class KafkaClickEventTransport implements ClickEventTransport {

    private static final long ACK_TIMEOUT_MS = 10_000;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;

    public KafkaClickEventTransport(KafkaTemplate<String, String> kafka, AppProperties props) {
        this.kafka = kafka;
        this.topic = props.analytics().topic();
    }

    @Override
    public Result publish(List<Message> batch) {
        List<CompletableFuture<SendResult<String, String>>> futures = new ArrayList<>(batch.size());
        Map<Long, String> failed = new HashMap<>();
        for (Message m : batch) {
            try {
                futures.add(kafka.send(topic, m.key(), m.payload()));
            } catch (Exception e) { // e.g. metadata unavailable within max.block.ms
                futures.add(CompletableFuture.failedFuture(e));
            }
        }
        Set<Long> delivered = new HashSet<>();
        long deadline = System.currentTimeMillis() + ACK_TIMEOUT_MS;
        for (int i = 0; i < batch.size(); i++) {
            long id = batch.get(i).id();
            try {
                futures.get(i).get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                delivered.add(id);
            } catch (Exception e) {
                failed.put(id, String.valueOf(e.getMessage()));
            }
        }
        return new Result(delivered, failed);
    }
}
