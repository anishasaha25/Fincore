package com.fincore.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fincore.events.EventEnvelope;
import com.fincore.events.EventHandler;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gives every settled transaction a category, once.
 *
 * <ul>
 *   <li>Payment events trigger the rule pass, so most categories appear as soon as money moves.</li>
 *   <li>A scheduled job sends what rules can't decide to the model in batches (one request
 *       categorises up to {@code categorize-batch-size} transactions) and back-fills history.</li>
 * </ul>
 * Results are stored, so a transaction costs at most one share of one request, ever. Only the
 * reference text and the amount go to the model: no names, no account numbers.
 */
@Component
public class TransactionCategorizer implements EventHandler {
    private static final Logger log = LoggerFactory.getLogger(TransactionCategorizer.class);

    record Candidate(UUID id, String ref, String kind, String reference, BigDecimal amount, boolean sameOwner, boolean brokerage) {
        CategoryRules.Facts facts() { return new CategoryRules.Facts(kind, reference, sameOwner, brokerage); }
    }

    private static final String PENDING = """
            SELECT t.id, t.public_ref AS ref, t.kind, t.reference, t.amount,
                   (sa.customer_id = da.customer_id) AS same_owner,
                   (sa.number = 'SYS-BROKER-INR' OR da.number = 'SYS-BROKER-INR') AS brokerage
            FROM transactions t
            JOIN accounts sa ON sa.id = t.source_account_id
            JOIN accounts da ON da.id = t.dest_account_id
            WHERE t.status IN ('SUCCESS', 'REVERSED')
              AND NOT EXISTS (SELECT 1 FROM txn_categories c WHERE c.transaction_id = t.id)
            ORDER BY t.created_at
            LIMIT :n
            """;

    static final String PROMPT = """
            You categorise payments for an Indian retail bank. Each item is one transfer between two \
            people, with the free-text reference the sender typed and the amount in rupees.
            Choose exactly one category per item from this list: %s.
            Use "Other" when the reference doesn't make the purpose clear.
            Reply with JSON only: {"items": [{"ref": "<the item's ref>", "category": "<category>"}]}, \
            one entry for every item, using the refs exactly as given.""".formatted(String.join(", ", CategoryRules.MODEL_CHOICES));

    /** Strict output: every category is one of the allowed names, so nothing needs guessing afterwards. */
    static final LlmClient.Schema REPLY = LlmClient.Schema.of("categories", """
            {"type": "object", "additionalProperties": false, "required": ["items"],
             "properties": {"items": {"type": "array", "items": {"type": "object", "additionalProperties": false,
               "required": ["ref", "category"],
               "properties": {"ref": {"type": "string"}, "category": {"type": "string", "enum": [%s]}}}}}}"""
            .formatted(CategoryRules.MODEL_CHOICES.stream().map(c -> '"' + c + '"').collect(Collectors.joining(", "))));

    private final JdbcClient jdbc;
    private final LlmClient llm;
    private final AiProperties props;
    private final AiUsage usage;
    private final ObjectMapper mapper;
    private volatile Instant pausedUntil = Instant.EPOCH;

    public TransactionCategorizer(JdbcClient jdbc, LlmClient llm, AiProperties props, AiUsage usage, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.llm = llm;
        this.props = props;
        this.usage = usage;
        this.mapper = mapper;
    }

    @Override
    public String name() { return "categorize"; }

    @Override
    public boolean accepts(String eventType) { return "payment.succeeded".equals(eventType) || "payment.reversed".equals(eventType); }

    /** Idempotent: rows are keyed by transaction, so a redelivered event changes nothing. */
    @Override
    public void handle(EventEnvelope e) { rulePass(200); }

    @Scheduled(fixedDelayString = "${fincore.ai.categorize-interval-ms:20000}", initialDelayString = "${fincore.ai.categorize-initial-delay-ms:10000}")
    public void run() {
        rulePass(1000);
        if (llm.enabled() && Instant.now().isAfter(pausedUntil)) modelPass();
    }

    public int rulePass(int limit) {
        int n = 0;
        for (Candidate c : pending(limit)) {
            var cat = CategoryRules.apply(c.facts());
            if (cat.isPresent()) n += save(c.id(), cat.get(), "RULE", null);
        }
        return n;
    }

    /** One request for up to a batch of transactions that rules couldn't place. */
    public int modelPass() {
        List<Candidate> batch = pending(500).stream()
                .filter(c -> CategoryRules.apply(c.facts()).isEmpty())
                .limit(props.categorizeBatchSize())
                .toList();
        if (batch.isEmpty() || !usage.appHasRoom()) return 0;

        ArrayNode items = mapper.createArrayNode();
        for (Candidate c : batch) {
            items.addObject().put("ref", c.ref()).put("reference", c.reference())
                    .put("amount", c.amount().setScale(0, RoundingMode.HALF_UP).longValue());
        }
        try {
            LlmClient.Completion r = llm.json(props.fastModel(),
                    List.of(LlmClient.Message.system(PROMPT), LlmClient.Message.user(items.toString())), 4000, REPLY);
            usage.record(AiUsage.SYSTEM, AiUsage.Feature.CATEGORIZE, r);
            Map<String, String> byRef = new HashMap<>();
            for (JsonNode item : r.json().path("items")) byRef.put(item.path("ref").asText(), item.path("category").asText());
            int n = 0;
            for (Candidate c : batch) n += save(c.id(), CategoryRules.normalise(byRef.get(c.ref())), "AI", r.model());
            log.info("categorised {} transactions with {}", n, r.model());
            return n;
        } catch (AiException e) {
            // Wait before trying again: quota and outages clear up; configuration needs a person.
            pausedUntil = Instant.now().plus(e.isConfiguration() ? Duration.ofHours(1) : Duration.ofMinutes(10));
            log.warn("categorisation paused until {}: {}", pausedUntil, e.code());
            return 0;
        }
    }

    private List<Candidate> pending(int limit) {
        return jdbc.sql(PENDING).param("n", limit).query(Candidate.class).list();
    }

    private int save(UUID txn, String category, String source, String model) {
        return jdbc.sql("""
                INSERT INTO txn_categories (transaction_id, category, source, model) VALUES (:t, :c, :s, :m)
                ON CONFLICT (transaction_id) DO NOTHING
                """).param("t", txn).param("c", category).param("s", source).param("m", model).update();
    }
}
