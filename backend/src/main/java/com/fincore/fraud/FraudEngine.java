package com.fincore.fraud;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fincore.events.EventEnvelope;
import com.fincore.events.EventHandler;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Screens every settled outgoing transfer against the rules stored in {@code fraud_rules}.
 * Runs after the payment has committed, so screening never adds latency to a transfer.
 *
 * <p>Idempotency: the event id is inserted into processed_events in the same transaction as
 * the flags; a redelivered event finds it there and is skipped. Flags are also unique per
 * (transaction, rule).
 */
@Component
public class FraudEngine implements EventHandler {
    private static final Logger log = LoggerFactory.getLogger(FraudEngine.class);
    record Rule(String code, String params, String severity) {}

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final VelocityStore velocity;

    public FraudEngine(JdbcClient jdbc, ObjectMapper mapper, VelocityStore velocity) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.velocity = velocity;
    }

    @Override
    public String name() { return "fraud"; }

    @Override
    public boolean accepts(String eventType) { return "payment.succeeded".equals(eventType); }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void handle(EventEnvelope e) {
        int fresh = jdbc.sql("INSERT INTO processed_events (consumer, event_id) VALUES ('fraud', :id) ON CONFLICT DO NOTHING")
                .param("id", e.id()).update();
        if (fresh == 0) return; // already screened

        JsonNode p = read(e.payload());
        if (!"TRANSFER".equals(p.path("kind").asText())) return;

        UUID txnId = UUID.fromString(p.path("transactionId").asText());
        long source = p.path("sourceAccountId").asLong();
        long dest = p.path("destAccountId").asLong();
        BigDecimal amount = new BigDecimal(p.path("amount").asText());
        Instant at = OffsetDateTime.parse(p.path("at").asText()).toInstant();

        List<Rule> rules = jdbc.sql("SELECT code, params::text AS params, severity FROM fraud_rules WHERE enabled")
                .query(Rule.class).list();
        int raised = 0;
        for (Rule r : rules) {
            JsonNode params = read(r.params());
            Map<String, Object> hit = switch (r.code()) {
                case "AMOUNT_THRESHOLD" -> amountThreshold(amount, params);
                case "VELOCITY" -> velocity(source, e.id(), at, params);
                case "NEW_BENE_LARGE" -> newBeneficiaryLarge(txnId, dest, amount, at, params);
                case "UNUSUAL_HOUR" -> unusualHour(at, params);
                default -> null;
            };
            if (hit != null) {
                raised += jdbc.sql("""
                        INSERT INTO fraud_flags (transaction_id, rule_code, detail) VALUES (:t, :r, CAST(:d AS jsonb))
                        ON CONFLICT (transaction_id, rule_code) DO NOTHING
                        """).param("t", txnId).param("r", r.code()).param("d", write(hit)).update();
            }
        }
        if (raised > 0) log.info("fraud flags raised txn={} count={}", txnId, raised);
    }

    private Map<String, Object> amountThreshold(BigDecimal amount, JsonNode params) {
        BigDecimal limit = new BigDecimal(params.path("amount").asText());
        return amount.compareTo(limit) >= 0 ? detail("amount", amount, "threshold", limit) : null;
    }

    private Map<String, Object> velocity(long source, UUID eventId, Instant at, JsonNode params) {
        int max = params.path("count").asInt();
        Duration window = Duration.ofSeconds(params.path("windowSeconds").asLong());
        long count = velocity.recordAndCount(Long.toString(source), eventId.toString(), at, window);
        return count > max ? detail("count", count, "max", max, "windowSeconds", window.toSeconds()) : null;
    }

    private Map<String, Object> newBeneficiaryLarge(UUID txnId, long dest, BigDecimal amount, Instant at, JsonNode params) {
        BigDecimal limit = new BigDecimal(params.path("amount").asText());
        if (amount.compareTo(limit) < 0) return null;
        OffsetDateTime added = jdbc.sql("""
                SELECT b.created_at FROM beneficiaries b JOIN transactions t ON t.initiated_by = b.customer_id
                WHERE t.id = :t AND b.account_id = :d
                """).param("t", txnId).param("d", dest).query(OffsetDateTime.class).optional().orElse(null);
        if (added == null) return null;
        Duration age = Duration.between(added.toInstant(), at);
        return age.toHours() < params.path("withinHours").asLong()
                ? detail("amount", amount, "beneficiaryAgeMinutes", age.toMinutes()) : null;
    }

    private Map<String, Object> unusualHour(Instant at, JsonNode params) {
        int hour = at.atZone(ZoneId.of(params.path("zone").asText("Asia/Kolkata"))).getHour();
        int from = params.path("fromHour").asInt(), to = params.path("toHour").asInt();
        return hour >= from && hour < to ? detail("localHour", hour, "window", from + ":00-" + to + ":00") : null;
    }

    private static Map<String, Object> detail(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1] instanceof BigDecimal b ? b.toPlainString() : kv[i + 1]);
        return m;
    }

    private JsonNode read(String s) {
        try { return mapper.readTree(s); } catch (Exception ex) { throw new IllegalArgumentException("bad event payload", ex); }
    }

    private String write(Object o) {
        try { return mapper.writeValueAsString(o); } catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}
