package com.fincore.admin;

import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.identity.Principals;
import com.fincore.payments.PaymentService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Refund workflow: the customer disputes a settled transfer, an admin approves (which runs a
 * reversal with compensating ledger entries) or rejects with a note.
 */
@Tag(name = "Refunds")
@RestController
public class RefundController {
    public record RefundView(long id, UUID transactionId, String ref, BigDecimal amount, String toAccount, String reason, String status,
                             String requestedBy, String decisionNote, UUID reversalId, OffsetDateTime createdAt, OffsetDateTime decidedAt) {}
    public record RequestBodyIn(@NotBlank @Size(max = 200) String reason) {}
    public record DecisionIn(@Size(max = 200) String note) {}

    private static final String SQL = """
            SELECT r.id, r.transaction_id, t.public_ref AS ref, t.amount, da.number AS to_account, r.reason, r.status,
                   c.full_name AS requested_by, r.decision_note, r.reversal_id, r.created_at, r.decided_at
            FROM refund_requests r JOIN transactions t ON t.id = r.transaction_id
            JOIN accounts da ON da.id = t.dest_account_id JOIN customers c ON c.id = r.requested_by
            """;

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final PaymentService payments;

    public RefundController(JdbcClient jdbc, AuditLog audit, PaymentService payments) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.payments = payments;
    }

    @PostMapping("/api/transfers/{id}/refund-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public RefundView request(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody RequestBodyIn in) {
        Actor actor = Principals.actor(jwt);
        record T(String kind, String status, long initiatedBy, OffsetDateTime createdAt) {}
        T t = jdbc.sql("SELECT kind, status, initiated_by, created_at FROM transactions WHERE id = :id").param("id", id)
                .query(T.class).optional().filter(x -> x.initiatedBy() == actor.id())
                .orElseThrow(() -> ApiException.notFound("Transfer"));
        if (!"TRANSFER".equals(t.kind()) || !"SUCCESS".equals(t.status())) {
            throw ApiException.unprocessable("not-refundable", "Only settled transfers can be disputed");
        }
        if (t.createdAt().isBefore(OffsetDateTime.now().minusDays(30))) {
            throw ApiException.unprocessable("dispute-window-closed", "Transfers can be disputed within 30 days");
        }
        try {
            long rid = jdbc.sql("INSERT INTO refund_requests (transaction_id, requested_by, reason) VALUES (:t, :c, :r) RETURNING id")
                    .param("t", id).param("c", actor.id()).param("r", in.reason().strip()).query(Long.class).single();
            audit.record(actor, "REFUND.REQUEST", "refund_request", Long.toString(rid), null, Map.of("transactionId", id, "reason", in.reason()));
            return one(rid);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("refund-already-requested", "A refund request for this transfer is already pending");
        }
    }

    @GetMapping("/api/refund-requests")
    public List<RefundView> mine(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.sql(SQL + " WHERE r.requested_by = :c ORDER BY r.id DESC").param("c", Principals.actor(jwt).id()).query(RefundView.class).list();
    }

    @GetMapping("/api/admin/refunds")
    public List<RefundView> queue(@RequestParam(defaultValue = "PENDING") String status) {
        return jdbc.sql(SQL + " WHERE (:s = 'ALL' OR r.status = :s) ORDER BY r.created_at DESC LIMIT 200")
                .param("s", status).query(RefundView.class).list();
    }

    @PostMapping("/api/admin/refunds/{id}/approve")
    @Transactional
    public RefundView approve(@AuthenticationPrincipal Jwt jwt, @PathVariable long id, @Valid @RequestBody DecisionIn in) {
        Actor actor = Principals.actor(jwt);
        RefundView r = lockPending(id);
        var reversal = payments.reverse(actor, r.transactionId(), "Refund approved: " + r.reason());
        jdbc.sql("""
                UPDATE refund_requests SET status = 'APPROVED', decided_by = :a, decision_note = :n, reversal_id = :rv, decided_at = now()
                WHERE id = :id
                """).param("a", actor.id()).param("n", in.note()).param("rv", reversal.id()).param("id", id).update();
        audit.record(actor, "REFUND.APPROVE", "refund_request", Long.toString(id), Map.of("status", "PENDING"),
                Map.of("status", "APPROVED", "reversalId", reversal.id()));
        return one(id);
    }

    @PostMapping("/api/admin/refunds/{id}/reject")
    @Transactional
    public RefundView reject(@AuthenticationPrincipal Jwt jwt, @PathVariable long id, @Valid @RequestBody DecisionIn in) {
        Actor actor = Principals.actor(jwt);
        if (in.note() == null || in.note().isBlank()) throw ApiException.unprocessable("note-required", "Add a note explaining the rejection");
        lockPending(id);
        jdbc.sql("UPDATE refund_requests SET status = 'REJECTED', decided_by = :a, decision_note = :n, decided_at = now() WHERE id = :id")
                .param("a", actor.id()).param("n", in.note()).param("id", id).update();
        audit.record(actor, "REFUND.REJECT", "refund_request", Long.toString(id), Map.of("status", "PENDING"), Map.of("status", "REJECTED", "note", in.note()));
        return one(id);
    }

    private RefundView lockPending(long id) {
        jdbc.sql("SELECT id FROM refund_requests WHERE id = :id FOR UPDATE").param("id", id).query(Long.class).optional()
                .orElseThrow(() -> ApiException.notFound("Refund request"));
        RefundView r = one(id);
        if (!"PENDING".equals(r.status())) throw ApiException.conflict("refund-decided", "This request already has a decision");
        return r;
    }

    private RefundView one(long id) {
        return jdbc.sql(SQL + " WHERE r.id = :id").param("id", id).query(RefundView.class).single();
    }
}
