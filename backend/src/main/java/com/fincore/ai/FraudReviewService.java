package com.fincore.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A model's second opinion on a fraud flag, for the admin reviewing it. The model gets facts,
 * not identities: the rule, the payment, the customer's recent pattern and how this rule's past
 * flags were decided. It suggests CLEAR, CONFIRM or REVIEW; the admin still decides, and the
 * suggestion is recorded next to their decision in the audit log.
 */
@Service
public class FraudReviewService {
    public record Review(long flagId, String summary, String recommendation, String confidence, List<String> reasons,
                         String model, String requestedBy, OffsetDateTime createdAt) {}

    static final String PROMPT = """
            You are a fraud analyst assistant at FinCore, an Indian retail bank. A screening rule flagged a \
            payment after it settled. Using only the facts provided, summarise the case for the human reviewer \
            and suggest a decision. The reviewer decides; you only advise.
            recommendation: CLEAR (consistent with the customer's normal behaviour), CONFIRM (looks fraudulent), \
            or REVIEW (needs more information, such as calling the customer).
            confidence: LOW, MEDIUM or HIGH.
            Reply with JSON only: {"summary": "<two or three plain sentences>", "recommendation": "...", \
            "confidence": "...", "reasons": ["<up to four short reasons, each based on a fact provided>"]}""";

    static final LlmClient.Schema REPLY = LlmClient.Schema.of("fraud_review", """
            {"type": "object", "additionalProperties": false, "required": ["summary", "recommendation", "confidence", "reasons"],
             "properties": {"summary": {"type": "string"},
               "recommendation": {"type": "string", "enum": ["CLEAR", "CONFIRM", "REVIEW"]},
               "confidence": {"type": "string", "enum": ["LOW", "MEDIUM", "HIGH"]},
               "reasons": {"type": "array", "items": {"type": "string"}}}}""");

    private static final Set<String> RECOMMENDATIONS = Set.of("CLEAR", "CONFIRM", "REVIEW");
    private static final Set<String> CONFIDENCE = Set.of("LOW", "MEDIUM", "HIGH");

    private final JdbcClient jdbc;
    private final LlmClient llm;
    private final AiProperties props;
    private final AiUsage usage;
    private final AuditLog audit;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public FraudReviewService(JdbcClient jdbc, LlmClient llm, AiProperties props, AiUsage usage, AuditLog audit, ObjectMapper mapper,
                              TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.llm = llm;
        this.props = props;
        this.usage = usage;
        this.audit = audit;
        this.mapper = mapper;
        this.tx = tx;
    }

    public Optional<Review> find(long flagId) {
        record Row(long flagId, String summary, String recommendation, String confidence, String reasons, String model,
                   String requestedBy, OffsetDateTime createdAt) {}
        return jdbc.sql("""
                SELECT r.flag_id, r.summary, r.recommendation, r.confidence, r.reasons::text AS reasons, r.model,
                       c.full_name AS requested_by, r.created_at
                FROM ai_fraud_reviews r JOIN customers c ON c.id = r.requested_by WHERE r.flag_id = :id
                """).param("id", flagId).query(Row.class).optional()
                .map(r -> new Review(r.flagId(), r.summary(), r.recommendation(), r.confidence(), list(r.reasons()), r.model(),
                        r.requestedBy(), r.createdAt()));
    }

    /** The model call happens outside any database transaction; only the save and its audit entry are transactional. */
    public Review generate(Actor admin, long flagId) {
        if (!llm.enabled()) throw AiException.disabled();
        ObjectNode facts = facts(flagId);
        String subject = AiUsage.customer(admin.id());
        usage.check(subject, AiUsage.Feature.FRAUD_REVIEW, props.dailyRequestsPerUser());

        LlmClient.Completion r = llm.json(props.chatModel(),
                List.of(LlmClient.Message.system(PROMPT), LlmClient.Message.user(facts.toString())), 1500, REPLY);
        usage.record(subject, AiUsage.Feature.FRAUD_REVIEW, r);

        JsonNode j = r.json();
        String summary = j.path("summary").asText("").strip();
        if (summary.isEmpty()) throw AiException.failed("The AI didn't return a summary. Try again.");
        String rec = j.path("recommendation").asText("").strip().toUpperCase();
        String conf = j.path("confidence").asText("").strip().toUpperCase();
        if (!RECOMMENDATIONS.contains(rec)) rec = "REVIEW";
        if (!CONFIDENCE.contains(conf)) conf = "LOW";
        ArrayNode reasons = mapper.createArrayNode();
        for (JsonNode x : j.path("reasons")) {
            String s = x.asText("").strip();
            if (!s.isEmpty() && reasons.size() < 4) reasons.add(s.length() > 200 ? s.substring(0, 200) : s);
        }

        String finalRec = rec, finalConf = conf, text = summary.length() > 1200 ? summary.substring(0, 1200) : summary;
        tx.executeWithoutResult(status -> {
            jdbc.sql("""
                    INSERT INTO ai_fraud_reviews (flag_id, summary, recommendation, confidence, reasons, model, requested_by)
                    VALUES (:f, :s, :r, :c, CAST(:reasons AS jsonb), :m, :by)
                    ON CONFLICT (flag_id) DO UPDATE SET summary = EXCLUDED.summary, recommendation = EXCLUDED.recommendation,
                        confidence = EXCLUDED.confidence, reasons = EXCLUDED.reasons, model = EXCLUDED.model,
                        requested_by = EXCLUDED.requested_by, created_at = now()
                    """).param("f", flagId).param("s", text).param("r", finalRec).param("c", finalConf)
                    .param("reasons", reasons.toString()).param("m", r.model()).param("by", admin.id()).update();
            audit.record(admin, "AI.FRAUD_REVIEW", "fraud_flag", Long.toString(flagId), Map.of(),
                    Map.of("recommendation", finalRec, "confidence", finalConf, "model", r.model()));
        });
        return find(flagId).orElseThrow();
    }

    /** What the model is told: facts about the flag and the customer's pattern, no names or numbers. */
    ObjectNode facts(long flagId) {
        record Flag(String ruleCode, String ruleDescription, String severity, String detail, String status, BigDecimal amount,
                    String txnStatus, String reference, OffsetDateTime createdAt, long customerId, long destAccountId,
                    boolean destIsOwn) {}
        Flag f = jdbc.sql("""
                SELECT f.rule_code, r.description AS rule_description, r.severity, f.detail::text AS detail, f.status,
                       t.amount, t.status AS txn_status, t.reference, t.created_at, t.initiated_by AS customer_id,
                       t.dest_account_id, (da.customer_id = t.initiated_by) AS dest_is_own
                FROM fraud_flags f
                JOIN fraud_rules r ON r.code = f.rule_code
                JOIN transactions t ON t.id = f.transaction_id
                JOIN accounts da ON da.id = t.dest_account_id
                WHERE f.id = :id
                """).param("id", flagId).query(Flag.class).optional().orElseThrow(() -> ApiException.notFound("Flag"));

        ObjectNode o = mapper.createObjectNode();
        ObjectNode flag = o.putObject("flag");
        flag.put("rule", f.ruleCode()).put("ruleDescription", f.ruleDescription()).put("severity", f.severity())
                .put("status", f.status()).put("raisedAt", f.createdAt().toString());
        try {
            flag.set("ruleDetail", mapper.readTree(f.detail()));
        } catch (IOException ignored) {
            // detail is informative only
        }
        ObjectNode pay = o.putObject("payment");
        pay.put("amount", f.amount()).put("status", f.txnStatus()).put("reference", f.reference() == null ? "" : f.reference())
                .put("toOwnAccount", f.destIsOwn());

        record Bene(OffsetDateTime createdAt) {}
        Optional<Bene> bene = jdbc.sql("SELECT created_at FROM beneficiaries WHERE customer_id = :c AND account_id = :a")
                .param("c", f.customerId()).param("a", f.destAccountId()).query(Bene.class).optional();
        pay.put("recipientIsSavedBeneficiary", bene.isPresent());
        bene.ifPresent(b -> pay.put("beneficiaryAddedMinutesBeforePayment",
                Math.max(0, java.time.Duration.between(b.createdAt(), f.createdAt()).toMinutes())));
        pay.put("earlierPaymentsToThisRecipient", jdbc.sql("""
                SELECT COUNT(*) FROM transactions WHERE initiated_by = :c AND dest_account_id = :a AND status = 'SUCCESS' AND created_at < :at
                """).param("c", f.customerId()).param("a", f.destAccountId()).param("at", f.createdAt()).query(Long.class).single());

        record Pattern(long payments, BigDecimal total, BigDecimal average, BigDecimal largest, long payees) {}
        Pattern p = jdbc.sql("""
                SELECT COUNT(*) AS payments, COALESCE(SUM(t.amount), 0) AS total, COALESCE(AVG(t.amount), 0) AS average,
                       COALESCE(MAX(t.amount), 0) AS largest, COUNT(DISTINCT t.dest_account_id) AS payees
                FROM transactions t JOIN accounts da ON da.id = t.dest_account_id
                WHERE t.initiated_by = :c AND t.kind = 'TRANSFER' AND t.status = 'SUCCESS' AND da.kind <> 'SYSTEM'
                  AND da.customer_id <> :c AND t.created_at >= :at - interval '90 days' AND t.created_at < :at
                """).param("c", f.customerId()).param("at", f.createdAt()).query(Pattern.class).single();
        ObjectNode hist = o.putObject("customerLast90Days");
        hist.put("paymentsToOthers", p.payments()).put("total", p.total().setScale(2, java.math.RoundingMode.HALF_UP))
                .put("average", p.average().setScale(2, java.math.RoundingMode.HALF_UP)).put("largest", p.largest())
                .put("distinctPayees", p.payees());
        hist.put("customerSinceDays", jdbc.sql("SELECT COALESCE(EXTRACT(DAY FROM now() - MIN(created_at)), 0)::bigint FROM accounts WHERE customer_id = :c")
                .param("c", f.customerId()).query(Long.class).single());

        record Count(String status, long n) {}
        ObjectNode prior = o.putObject("customerEarlierFlags");
        jdbc.sql("""
                SELECT f.status, COUNT(*) AS n FROM fraud_flags f JOIN transactions t ON t.id = f.transaction_id
                WHERE t.initiated_by = :c AND f.id <> :id GROUP BY f.status
                """).param("c", f.customerId()).param("id", flagId).query(Count.class).list()
                .forEach(c -> prior.put(c.status(), c.n()));
        ObjectNode past = o.putObject("pastDecisionsForThisRule");
        jdbc.sql("SELECT status, COUNT(*) AS n FROM fraud_flags WHERE rule_code = :r AND status IN ('CLEARED', 'CONFIRMED') GROUP BY status")
                .param("r", f.ruleCode()).query(Count.class).list()
                .forEach(c -> past.put(c.status(), c.n()));
        return o;
    }

    private List<String> list(String json) {
        List<String> out = new ArrayList<>();
        try {
            for (JsonNode n : mapper.readTree(json)) out.add(n.asText());
        } catch (IOException ignored) {
            // stored by us as a JSON array; unreadable means empty
        }
        return out;
    }
}
