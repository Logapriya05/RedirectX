package com.logapriya.redirectx.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;

import com.logapriya.redirectx.support.Await;
import com.logapriya.redirectx.support.Containers;
import com.logapriya.redirectx.support.IntegrationTestBase;

/** The full Kafka path: outbox -> broker -> consumer group -> idempotent aggregates, plus its failure modes. */
@TestPropertySource(properties = "app.analytics.transport=kafka")
class KafkaPipelineIT extends IntegrationTestBase {

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    static final String TOPIC = "redirectx.click-events.v1";

    @Autowired ClickCaptureService capture;
    @Autowired OutboxPublisher publisher;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired ClickEventCodec codec;
    @Autowired KafkaListenerEndpointRegistry listeners;
    @Autowired io.micrometer.core.instrument.MeterRegistry metrics;

    private long dailyTotal(long linkId) {
        Long n = jdbc.queryForObject("SELECT coalesce(sum(total_clicks),0) FROM link_daily_stats WHERE link_id = ?", Long.class, linkId);
        return n == null ? 0 : n;
    }

    private long pendingOutbox() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class);
    }

    private long newLink(String alias) throws Exception {
        String t = registerAndGetToken(alias + "@x.com");
        return createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"" + alias + "\"}").get("id").asLong();
    }

    private ClickEvent event(long linkId) {
        return new ClickEvent(1, UUID.randomUUID(), linkId, Instant.now(), "t.co", "mobile", "v-" + UUID.randomUUID());
    }

    @Test
    void redirectClicksFlowThroughKafkaIntoAggregates() throws Exception {
        long id = newLink("kflow");
        for (int i = 0; i < 3; i++) mvc.perform(get("/r/kflow"));
        Await.until(Duration.ofSeconds(5), "outbox rows", () -> { capture.drainNow(); return pendingOutbox() == 3; });

        publisher.publishBatch();
        assertThat(pendingOutbox()).isZero(); // marked published only after broker ack
        Await.until(Duration.ofSeconds(30), "consumer to aggregate 3 clicks", () -> dailyTotal(id) == 3);
    }

    @Test
    void duplicateKafkaDeliveryIsCountedOnce() throws Exception {
        long id = newLink("kdup");
        String payload = codec.encode(event(id));
        for (int i = 0; i < 3; i++) kafka.send(TOPIC, String.valueOf(id), payload).get(10, TimeUnit.SECONDS);
        String marker = codec.encode(event(id)); // a distinct event sent after the duplicates
        kafka.send(TOPIC, String.valueOf(id), marker).get(10, TimeUnit.SECONDS);

        // Same partition (same key) => in-order: once the marker is applied, all duplicates were seen
        Await.until(Duration.ofSeconds(30), "marker event", () -> dailyTotal(id) == 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM click_events WHERE link_id = ?", Long.class, id)).isEqualTo(2);
    }

    @Test
    void poisonMessageGoesToDeadLetterTopicAndDoesNotBlockThePartition() throws Exception {
        long id = newLink("kpoison");
        String poisonKey = "poison-" + UUID.randomUUID();
        kafka.send(TOPIC, String.valueOf(id), "{not json " + poisonKey).get(10, TimeUnit.SECONDS);
        kafka.send(TOPIC, String.valueOf(id), codec.encode(event(id))).get(10, TimeUnit.SECONDS);

        Await.until(Duration.ofSeconds(30), "valid event after poison", () -> dailyTotal(id) == 1);
        assertThat(readDeadLetters()).anySatisfy(r -> {
            assertThat(r.value()).contains(poisonKey);
            // Batch listener wraps the cause in BatchListenerFailedException; the message identifies the poison
            assertThat(new String(r.headers().lastHeader("kafka_dlt-exception-message").value()))
                    .contains("Unparseable click event");
        });
        // Operators see it without reading the DLT: dead-letter counter and the consumer lag gauge exist
        double dead = metrics.find("redirectx.kafka.dead_lettered").counters().stream().mapToDouble(c -> c.count()).sum();
        assertThat(metrics.find("redirectx.kafka.dead_lettered").tag("exception", "InvalidEventException").counter())
                .as("tagged by the real cause, not Spring's wrapper").isNotNull();
        assertThat(dead).isGreaterThanOrEqualTo(1);
        assertThat(metrics.find("kafka.consumer.fetch.manager.records.lag.max").gauges()).isNotEmpty();
    }

    private List<ConsumerRecord<String, String>> readDeadLetters() {
        Properties p = new Properties();
        p.putAll(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName()));
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(p)) {
            c.subscribe(List.of(TOPIC + ".DLT"));
            List<ConsumerRecord<String, String>> out = new java.util.ArrayList<>();
            long deadline = System.currentTimeMillis() + 15_000;
            while (out.isEmpty() && System.currentTimeMillis() < deadline) {
                c.poll(Duration.ofMillis(500)).forEach(out::add);
            }
            return out;
        }
    }

    @Test
    void dbOutageDeadLettersOnlyTheFailingEventAndReplayCountsItOnce() throws Exception {
        long id = newLink("kreplay");
        ClickEvent ev = event(id);
        double retriesBefore = metrics.counter("redirectx.kafka.retries").count();
        var docker = POSTGRES.getDockerClient();
        docker.pauseContainerCmd(POSTGRES.getContainerId()).exec();
        ConsumerRecord<String, String> dead;
        try {
            kafka.send(TOPIC, String.valueOf(id), codec.encode(ev)).get(10, TimeUnit.SECONDS);
            dead = awaitDeadLetter(ev.eventId().toString(), Duration.ofSeconds(90));
        } finally {
            docker.unpauseContainerCmd(POSTGRES.getContainerId()).exec();
        }
        assertThat(metrics.counter("redirectx.kafka.retries").count()).as("transient failure was retried first").isGreaterThan(retriesBefore);
        assertThat(dead.key()).isEqualTo(String.valueOf(id));
        Await.until(Duration.ofSeconds(30), "database back", () -> {
            try { jdbc.queryForObject("SELECT 1", Integer.class); return true; } catch (Exception e) { return false; }
        });
        assertThat(dailyTotal(id)).isZero();

        // Replay as in docs/runbook.md section 4: same key and value back onto the main topic, done twice by mistake
        kafka.send(TOPIC, dead.key(), dead.value()).get(10, TimeUnit.SECONDS);
        kafka.send(TOPIC, dead.key(), dead.value()).get(10, TimeUnit.SECONDS);
        Await.until(Duration.ofSeconds(30), "replayed click counted", () -> dailyTotal(id) == 1);
        Thread.sleep(2000);
        assertThat(dailyTotal(id)).as("second replay deduplicated by event id").isEqualTo(1);
    }

    private ConsumerRecord<String, String> awaitDeadLetter(String needle, Duration timeout) {
        Properties p = new Properties();
        p.putAll(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName()));
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(p)) {
            c.subscribe(List.of(TOPIC + ".DLT"));
            long deadline = System.currentTimeMillis() + timeout.toMillis();
            while (System.currentTimeMillis() < deadline) {
                for (var r : c.poll(Duration.ofMillis(500))) {
                    if (r.value() != null && r.value().contains(needle)) return r;
                }
            }
        }
        throw new AssertionError("no dead letter containing " + needle);
    }

    @Test
    void brokerOutageLeavesRecoverableBacklogNotLoss() throws Exception {
        long id = newLink("koutage");
        var docker = KAFKA.getDockerClient();
        docker.pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            mvc.perform(get("/r/koutage")).andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(302));
            Await.until(Duration.ofSeconds(5), "outbox row", () -> { capture.drainNow(); return pendingOutbox() == 1; });
            assertThat(publisher.publishBatch()).isEqualTo(-1); // send fails, batch stops
            assertThat(pendingOutbox()).isEqualTo(1);           // row kept, attempts+1, backoff
        } finally {
            docker.unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
        jdbc.update("UPDATE outbox_events SET next_attempt_at = now()"); // skip the 2 s backoff wait
        Await.until(Duration.ofSeconds(30), "outbox drained after recovery", () -> { publisher.publishBatch(); return pendingOutbox() == 0; });
        Await.until(Duration.ofSeconds(30), "click aggregated after recovery", () -> dailyTotal(id) == 1);
    }

    @Test
    void consumerRestartResumesFromCommittedOffset() throws Exception {
        long id = newLink("krestart");
        listeners.getListenerContainers().forEach(c -> c.stop());
        try {
            for (int i = 0; i < 4; i++) kafka.send(TOPIC, String.valueOf(id), codec.encode(event(id))).get(10, TimeUnit.SECONDS);
            Thread.sleep(1500);
            assertThat(dailyTotal(id)).isZero(); // nothing consumed while stopped
        } finally {
            listeners.getListenerContainers().forEach(c -> c.start());
        }
        Await.until(Duration.ofSeconds(60), "backlog consumed after restart", () -> dailyTotal(id) == 4);
    }
}
