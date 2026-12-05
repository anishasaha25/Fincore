package com.fincore.events;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional-outbox relay. Claims a batch of unpublished rows with FOR UPDATE SKIP LOCKED
 * (so several app instances never publish the same row concurrently), publishes them in
 * creation order, and marks them sent. A failure increments attempts and records the error;
 * after {@code maxAttempts} the row is parked with dead_at so it stops blocking the queue.
 */
@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    record Row(UUID id, String aggregateId, String eventType, String payload, String correlationId, int attempts) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final EventPublisher publisher;
    private final int maxAttempts;

    public OutboxRelay(JdbcClient jdbc, TransactionTemplate tx, EventPublisher publisher,
                       @Value("${fincore.events.max-attempts:5}") int maxAttempts) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.publisher = publisher;
        this.maxAttempts = maxAttempts;
    }

    private final java.util.concurrent.atomic.AtomicBoolean paused = new java.util.concurrent.atomic.AtomicBoolean();

    /** Lets the local demo seeder write dated history before anything is screened. */
    public void pause() { paused.set(true); }

    public void resume() { paused.set(false); }

    @Scheduled(fixedDelayString = "${fincore.events.relay-interval-ms:500}")
    public void tick() {
        if (paused.get()) return;
        int n;
        do {
            n = drainOnce(100);
        } while (n == 100);
    }

    /** @return number of rows claimed in this batch */
    public int drainOnce(int batch) {
        Integer claimed = tx.execute(status -> {
            List<Row> rows = jdbc.sql("""
                    SELECT id, aggregate_id, event_type, payload::text AS payload, correlation_id, attempts
                    FROM outbox_events
                    WHERE published_at IS NULL AND dead_at IS NULL
                    ORDER BY created_at
                    LIMIT :n
                    FOR UPDATE SKIP LOCKED
                    """).param("n", batch).query(Row.class).list();
            for (Row r : rows) {
                try {
                    publisher.publish(new EventEnvelope(r.id(), r.aggregateId(), r.eventType(), r.payload(), r.correlationId()));
                    jdbc.sql("UPDATE outbox_events SET published_at = now(), attempts = attempts + 1, last_error = NULL WHERE id = :id")
                            .param("id", r.id()).update();
                } catch (Exception e) {
                    boolean dead = r.attempts() + 1 >= maxAttempts;
                    String msg = String.valueOf(e.getMessage());
                    jdbc.sql("""
                            UPDATE outbox_events SET attempts = attempts + 1, last_error = :err,
                                   dead_at = CASE WHEN :dead THEN now() END
                            WHERE id = :id
                            """)
                            .param("err", msg.length() > 300 ? msg.substring(0, 300) : msg)
                            .param("dead", dead).param("id", r.id()).update();
                    log.warn("outbox publish failed id={} attempt={} dead={}: {}", r.id(), r.attempts() + 1, dead, msg);
                }
            }
            return rows.size();
        });
        return claimed == null ? 0 : claimed;
    }
}
