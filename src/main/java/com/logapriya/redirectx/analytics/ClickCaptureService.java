package com.logapriya.redirectx.analytics;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.logapriya.redirectx.common.AppProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Decouples the redirect from analytics. The request thread only builds a small event and does a
 * non-blocking offer() onto a bounded in-memory queue. A single background writer drains the queue
 * and batch-inserts the events into outbox_events. From the outbox onward delivery is reliable
 * (at-least-once); see DECISIONS.md ADR-005 for the trade-off of the in-memory hop.
 */
@Service
public class ClickCaptureService implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ClickCaptureService.class);
    private static final int BATCH = 500;
    private static final String INSERT = """
            INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, payload, created_at)
            VALUES (?, 'link', ?, ?, ?, ?)""";

    private final BlockingQueue<ClickEvent> queue;
    private final RequestClassifier classifier;
    private final ClickEventCodec codec;
    private final JdbcTemplate jdbc;
    private final Counter captured, dropped, writeFailures;
    private volatile boolean running;
    private Thread writer;

    public ClickCaptureService(AppProperties props, RequestClassifier classifier, ClickEventCodec codec,
                               JdbcTemplate jdbc, MeterRegistry metrics) {
        this.queue = new ArrayBlockingQueue<>(props.analytics().captureQueueCapacity());
        this.classifier = classifier;
        this.codec = codec;
        this.jdbc = jdbc;
        this.captured = metrics.counter("redirectx.clicks.captured");
        this.dropped = metrics.counter("redirectx.clicks.dropped");
        this.writeFailures = metrics.counter("redirectx.clicks.outbox_write_failures");
        metrics.gaugeCollectionSize("redirectx.clicks.capture_queue", List.of(), queue);
    }

    public void capture(long linkId, HttpServletRequest req) {
        Instant now = Instant.now();
        String ua = req.getHeader("User-Agent");
        ClickEvent event = new ClickEvent(ClickEvent.CURRENT_VERSION, UUID.randomUUID(), linkId, now,
                RequestClassifier.referrerDomain(req.getHeader("Referer")),
                RequestClassifier.deviceCategory(ua),
                classifier.visitorKey(now.atOffset(ZoneOffset.UTC).toLocalDate(), req.getRemoteAddr(), ua));
        if (queue.offer(event)) {
            captured.increment();
        } else {
            dropped.increment(); // backpressure: shed analytics, never slow the redirect
        }
    }

    private void runWriter() {
        List<ClickEvent> batch = new ArrayList<>(BATCH);
        while (running || !queue.isEmpty()) {
            try {
                ClickEvent first = queue.poll(250, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                batch.add(first);
                queue.drainTo(batch, BATCH - 1);
                writeWithRetry(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                batch.clear();
            }
        }
    }

    private void writeWithRetry(List<ClickEvent> batch) throws InterruptedException {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                flush(batch);
                return;
            } catch (Exception e) {
                writeFailures.increment();
                log.warn("Outbox batch insert failed (attempt {}/3, {} events): {}", attempt, batch.size(), e.toString());
                if (running) Thread.sleep(500L * attempt);
            }
        }
        dropped.increment(batch.size());
        log.error("Dropped {} click events after repeated outbox write failures", batch.size());
    }

    void flush(List<ClickEvent> batch) {
        jdbc.batchUpdate(INSERT, batch, batch.size(), (ps, e) -> {
            ps.setObject(1, e.eventId());
            ps.setString(2, String.valueOf(e.linkId()));
            ps.setString(3, ClickEvent.TYPE);
            ps.setString(4, codec.encode(e));
            ps.setTimestamp(5, Timestamp.from(e.occurredAt()));
        });
    }

    /** Test hook: synchronously writes everything currently queued. */
    public void drainNow() {
        List<ClickEvent> batch = new ArrayList<>();
        queue.drainTo(batch);
        if (!batch.isEmpty()) flush(batch);
    }

    @Override
    public void start() {
        running = true;
        writer = Thread.ofPlatform().name("click-outbox-writer").daemon(true).start(this::runWriter);
    }

    @Override
    public void stop() {
        running = false; // writer exits after draining what is left
        try {
            if (writer != null) writer.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() { return running; }
}
