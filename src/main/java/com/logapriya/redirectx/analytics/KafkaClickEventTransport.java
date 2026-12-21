package com.logapriya.redirectx.analytics;

import java.util.concurrent.TimeUnit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.AppProperties;

/** Sends to Kafka and waits for the broker ack (acks=all, idempotent producer). Key = linkId. */
@Component
@ConditionalOnProperty(name = "app.analytics.transport", havingValue = "kafka")
public class KafkaClickEventTransport implements ClickEventTransport {

    private final KafkaTemplate<String, String> kafka;
    private final String topic;

    public KafkaClickEventTransport(KafkaTemplate<String, String> kafka, AppProperties props) {
        this.kafka = kafka;
        this.topic = props.analytics().topic();
    }

    @Override
    public void publish(String key, String payload) throws Exception {
        kafka.send(topic, key, payload).get(10, TimeUnit.SECONDS);
    }
}
