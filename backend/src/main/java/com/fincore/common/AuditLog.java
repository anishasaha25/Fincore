package com.fincore.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Append-only audit trail. Failure policy (ADR-005): the audit row is written in the SAME
 * transaction as the change it describes, so if auditing fails the change rolls back.
 * A money movement without an audit record is treated as worse than a failed request.
 */
@Component
public class AuditLog {
    private final JdbcClient jdbc;
    private final Json json;

    public AuditLog(JdbcClient jdbc, Json json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Actor actor, String action, String entityType, String entityId, Object before, Object after) {
        jdbc.sql("""
                INSERT INTO audit_logs (actor_id, actor_role, action, entity_type, entity_id,
                                        before_state, after_state, correlation_id)
                VALUES (:actor, :role, :action, :etype, :eid, CAST(:before AS jsonb), CAST(:after AS jsonb), :cid)
                """)
                .param("actor", actor.id())
                .param("role", actor.role())
                .param("action", action)
                .param("etype", entityType)
                .param("eid", entityId)
                .param("before", json.write(before))
                .param("after", json.write(after))
                .param("cid", CorrelationIdFilter.current())
                .update();
    }
}
