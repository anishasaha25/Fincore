package com.fincore.common;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only audit trail for ADMIN and AUDITOR roles. Keyset-paginated, newest first. */
@Tag(name = "Admin · Audit")
@Validated
@RestController
@RequestMapping("/api/admin/audit-logs")
public class AuditController {
    public record AuditRow(long id, Long actorId, String actorRole, String action, String entityType, String entityId,
                           String beforeState, String afterState, String correlationId, OffsetDateTime createdAt) {}
    public record Page(List<AuditRow> items, Long nextBefore) {}

    private final JdbcClient jdbc;

    public AuditController(JdbcClient jdbc) { this.jdbc = jdbc; }

    @GetMapping
    public Page list(@RequestParam(required = false) String entityType,
                     @RequestParam(required = false) String entityId,
                     @RequestParam(required = false) Long before,
                     @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
        List<AuditRow> items = jdbc.sql("""
                SELECT id, actor_id, actor_role, action, entity_type, entity_id,
                       before_state::text AS before_state, after_state::text AS after_state, correlation_id, created_at
                FROM audit_logs
                WHERE (CAST(:etype AS VARCHAR) IS NULL OR entity_type = :etype)
                  AND (CAST(:eid AS VARCHAR) IS NULL OR entity_id = :eid)
                  AND (CAST(:before AS BIGINT) IS NULL OR id < :before)
                ORDER BY id DESC LIMIT :size
                """)
                .param("etype", entityType).param("eid", entityId).param("before", before).param("size", size)
                .query(AuditRow.class).list();
        return new Page(items, items.size() == size ? items.get(items.size() - 1).id() : null);
    }
}
