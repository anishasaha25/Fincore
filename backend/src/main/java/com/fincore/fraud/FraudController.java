package com.fincore.fraud;

import com.fasterxml.jackson.databind.JsonNode;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.identity.Principals;
import com.fincore.payments.PaymentService;
import com.fincore.payments.PaymentStatus;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin · Fraud")
@RestController
@RequestMapping("/api/admin/fraud")
public class FraudController {
    public record FlagView(long id, String ruleCode, String ruleDescription, String severity, String detail, String status,
                           OffsetDateTime createdAt, String decisionNote, String reviewedBy, OffsetDateTime reviewedAt,
                           UUID transactionId, String ref, BigDecimal amount, String txnStatus,
                           String fromAccount, String toAccount, String customerName, long customerId) {}
    public record RuleView(String code, String description, boolean enabled, String params, String severity, OffsetDateTime updatedAt) {}
    public record Decision(@NotNull @Pattern(regexp = "CLEARED|CONFIRMED") String decision,
                           @Size(max = 200) String note, boolean reverse) {}
    public record RuleUpdate(@NotNull Boolean enabled, @NotNull JsonNode params, @NotNull @Pattern(regexp = "LOW|MEDIUM|HIGH") String severity) {}

    private static final String FLAG_SQL = """
            SELECT f.id, f.rule_code, r.description AS rule_description, r.severity, f.detail::text AS detail, f.status,
                   f.created_at, f.decision_note, rv.full_name AS reviewed_by, f.reviewed_at,
                   t.id AS transaction_id, t.public_ref AS ref, t.amount, t.status AS txn_status,
                   sa.number AS from_account, da.number AS to_account, c.full_name AS customer_name, c.id AS customer_id
            FROM fraud_flags f
            JOIN fraud_rules r ON r.code = f.rule_code
            JOIN transactions t ON t.id = f.transaction_id
            JOIN accounts sa ON sa.id = t.source_account_id
            JOIN accounts da ON da.id = t.dest_account_id
            JOIN customers c ON c.id = t.initiated_by
            LEFT JOIN customers rv ON rv.id = f.reviewed_by
            """;

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final PaymentService payments;

    public FraudController(JdbcClient jdbc, AuditLog audit, PaymentService payments) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.payments = payments;
    }

    /** Review queue. Default: everything still needing a decision, highest severity first. */
    @GetMapping("/flags")
    public List<FlagView> flags(@RequestParam(defaultValue = "open") String view) {
        String where = switch (view) {
            case "open" -> "WHERE f.status IN ('OPEN','IN_REVIEW')";
            case "closed" -> "WHERE f.status IN ('CLEARED','CONFIRMED')";
            default -> "";
        };
        return jdbc.sql(FLAG_SQL + where + """
                 ORDER BY CASE r.severity WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 ELSE 2 END, f.created_at DESC LIMIT 200
                """).query(FlagView.class).list();
    }

    @PostMapping("/flags/{id}/claim")
    @Transactional
    public FlagView claim(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        Actor actor = Principals.actor(jwt);
        int n = jdbc.sql("UPDATE fraud_flags SET status = 'IN_REVIEW', reviewed_by = :a WHERE id = :id AND status = 'OPEN'")
                .param("a", actor.id()).param("id", id).update();
        if (n == 0) throw ApiException.conflict("flag-not-open", "This flag is already being reviewed or closed");
        audit.record(actor, "FRAUD.CLAIM", "fraud_flag", Long.toString(id), Map.of("status", "OPEN"), Map.of("status", "IN_REVIEW"));
        return one(id);
    }

    /** CONFIRMED with reverse=true also reverses the payment in the same transaction. */
    @PostMapping("/flags/{id}/decision")
    @Transactional
    public FlagView decide(@AuthenticationPrincipal Jwt jwt, @PathVariable long id, @Valid @RequestBody Decision d) {
        Actor actor = Principals.actor(jwt);
        FlagView before = jdbc.sql(FLAG_SQL + " WHERE f.id = :id FOR UPDATE OF f").param("id", id).query(FlagView.class).optional()
                .orElseThrow(() -> ApiException.notFound("Flag"));
        if (!before.status().equals("OPEN") && !before.status().equals("IN_REVIEW")) {
            throw ApiException.conflict("flag-closed", "This flag already has a decision");
        }
        jdbc.sql("""
                UPDATE fraud_flags SET status = :s, decision_note = :n, reviewed_by = :a, reviewed_at = now() WHERE id = :id
                """).param("s", d.decision()).param("n", d.note()).param("a", actor.id()).param("id", id).update();
        if ("CONFIRMED".equals(d.decision()) && d.reverse() && PaymentStatus.SUCCESS.name().equals(before.txnStatus())) {
            payments.reverse(actor, before.transactionId(), "Fraud confirmed (flag " + id + ")");
        }
        String aiSuggested = jdbc.sql("SELECT recommendation FROM ai_fraud_reviews WHERE flag_id = :id").param("id", id)
                .query(String.class).optional().orElse("");
        audit.record(actor, "FRAUD.DECISION", "fraud_flag", Long.toString(id), Map.of("status", before.status()),
                Map.of("status", d.decision(), "reversed", d.reverse(), "note", d.note() == null ? "" : d.note(),
                        "aiRecommendation", aiSuggested));
        return one(id);
    }

    @GetMapping("/rules")
    public List<RuleView> rules() {
        return jdbc.sql("SELECT code, description, enabled, params::text AS params, severity, updated_at FROM fraud_rules ORDER BY code")
                .query(RuleView.class).list();
    }

    @PutMapping("/rules/{code}")
    @Transactional
    public RuleView updateRule(@AuthenticationPrincipal Jwt jwt, @PathVariable String code, @Valid @RequestBody RuleUpdate u) {
        RuleView before = rules().stream().filter(r -> r.code().equals(code)).findFirst().orElseThrow(() -> ApiException.notFound("Rule"));
        validateParams(code, u.params());
        jdbc.sql("UPDATE fraud_rules SET enabled = :e, params = CAST(:p AS jsonb), severity = :s, updated_at = now() WHERE code = :c")
                .param("e", u.enabled()).param("p", u.params().toString()).param("s", u.severity()).param("c", code).update();
        RuleView after = rules().stream().filter(r -> r.code().equals(code)).findFirst().orElseThrow();
        audit.record(Principals.actor(jwt), "FRAUD.RULE_UPDATE", "fraud_rule", code, before, after);
        return after;
    }

    /** Thresholds are configurable, but only with the fields the engine reads, and only sane values. */
    private static void validateParams(String code, JsonNode p) {
        boolean ok = switch (code) {
            case "AMOUNT_THRESHOLD" -> positiveDecimal(p, "amount");
            case "VELOCITY" -> p.path("count").asInt(0) >= 1 && p.path("windowSeconds").asInt(0) >= 10;
            case "NEW_BENE_LARGE" -> positiveDecimal(p, "amount") && p.path("withinHours").asInt(0) >= 1;
            case "UNUSUAL_HOUR" -> p.path("fromHour").asInt(-1) >= 0 && p.path("toHour").asInt(-1) <= 24
                    && p.path("fromHour").asInt() < p.path("toHour").asInt();
            default -> false;
        };
        if (!ok) throw ApiException.unprocessable("invalid-rule-params", "Rule parameters are missing or out of range for " + code);
    }

    private static boolean positiveDecimal(JsonNode p, String field) {
        try { return new BigDecimal(p.path(field).asText()).signum() > 0; } catch (NumberFormatException e) { return false; }
    }

    private FlagView one(long id) {
        return jdbc.sql(FLAG_SQL + " WHERE f.id = :id").param("id", id).query(FlagView.class).single();
    }
}
