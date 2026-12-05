package com.fincore.common;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional outbox writer. Events commit atomically with the state change; a relay
 * (Phase B3) publishes unpublished rows to Kafka keyed by {@code aggregateId}.
 */
@Component
public class Outbox {
    private final JdbcClient jdbc;
    private final Json json;

    public Outbox(JdbcClient jdbc, Json json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID append(String aggregateType, String aggregateId, String eventType, Object payload) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, correlation_id)
                VALUES (:id, :atype, :aid, :etype, CAST(:payload AS jsonb), :cid)
                """)
                .param("id", id)
                .param("atype", aggregateType)
                .param("aid", aggregateId)
                .param("etype", eventType)
                .param("payload", json.write(payload))
                .param("cid", CorrelationIdFilter.current())
                .update();
        return id;
    }
}
