package com.fincore.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.payments.PaymentService;
import com.fincore.payments.PaymentService.TransferCommand;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * The AI features against the real schema, with a scripted model in place of the provider: what
 * gets sent, what gets stored, and what a model is never allowed to do.
 */
@Import(AiFeaturesTest.FakeModel.class)
@TestPropertySource(properties = "fincore.ai.daily-requests-per-user=3")
class AiFeaturesTest extends PostgresIntegrationTest {

    /** Answers from a script and remembers every prompt it was sent. */
    static class ScriptedLlm implements LlmClient {
        final Deque<Function<List<Message>, String>> script = new ArrayDeque<>();
        final List<List<Message>> calls = new ArrayList<>();
        final ObjectMapper mapper = new ObjectMapper();

        public boolean enabled() { return true; }
        public String provider() { return "Scripted"; }
        public Completion json(String model, List<Message> messages, int maxTokens) {
            calls.add(messages);
            var next = script.poll();
            if (next == null) throw AiException.busy("no scripted answer");
            try {
                return new Completion(mapper.readTree(next.apply(messages)), 120, 30, "scripted-model");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @TestConfiguration
    static class FakeModel {
        @Bean @Primary ScriptedLlm scriptedLlm() { return new ScriptedLlm(); }
    }

    @Autowired ScriptedLlm llm;
    @Autowired TestData data;
    @Autowired PaymentService payments;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionCategorizer categorizer;
    @Autowired SpendingService spending;
    @Autowired AssistantService assistant;
    @Autowired FraudReviewService reviews;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void reset() {
        llm.script.clear();
        llm.calls.clear();
    }

    private void beneficiary(Actor owner, long account, String nickname) {
        jdbc.sql("INSERT INTO beneficiaries (customer_id, account_id, nickname) VALUES (:c, :a, :n)")
                .param("c", owner.id()).param("a", account).param("n", nickname).update();
    }

    private UUID lastTransferFrom(long account) {
        return jdbc.sql("SELECT id FROM transactions WHERE source_account_id = :a ORDER BY created_at DESC LIMIT 1")
                .param("a", account).query(UUID.class).single();
    }

    @Test
    @DisplayName("Rules categorise what the ledger decides; one batched model call handles the rest, and spending adds up")
    void categoriseAndSummarise() {
        Actor anisha = data.customer("CUSTOMER");
        Actor friend = data.customer("CUSTOMER");
        long savings = data.fundedAccount(anisha, "10000.00");
        long current = data.account(anisha);
        long theirs = data.account(friend);
        beneficiary(anisha, theirs, "Friend");
        payments.transfer(anisha, "ai-cat-1", new TransferCommand(savings, theirs, new BigDecimal("750.00"), "Dinner at Toit"));
        UUID dinner = lastTransferFrom(savings);
        payments.transfer(anisha, "ai-cat-2", new TransferCommand(savings, current, new BigDecimal("1000.00"), "Move money"));

        // Only this test's dinner should be waiting for the model, whatever other tests left behind.
        jdbc.sql("""
                INSERT INTO txn_categories (transaction_id, category, source)
                SELECT t.id, 'Other', 'RULE' FROM transactions t
                WHERE t.id <> :d AND NOT EXISTS (SELECT 1 FROM txn_categories c WHERE c.transaction_id = t.id)
                  AND t.source_account_id <> :s
                ON CONFLICT (transaction_id) DO NOTHING
                """).param("d", dinner).param("s", savings).update();

        categorizer.rulePass(1000);
        llm.script.add(msgs -> {
            ObjectNode out = mapper.createObjectNode();
            ArrayNode items = out.putArray("items");
            try {
                for (JsonNode item : mapper.readTree(msgs.get(1).content())) items.addObject().put("ref", item.get("ref").asText()).put("category", "food & dining");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return out.toString();
        });
        assertThat(categorizer.modelPass()).isEqualTo(1);

        assertThat(llm.calls).hasSize(1);
        String sent = llm.calls.getFirst().get(1).content();
        assertThat(sent).contains("Dinner at Toit").doesNotContain("Test User").doesNotContain("FC");

        record Cat(String category, String source) {}
        Cat c = jdbc.sql("SELECT category, source FROM txn_categories WHERE transaction_id = :t").param("t", dinner).query(Cat.class).single();
        assertThat(c).isEqualTo(new Cat("Food & dining", "AI"));

        SpendingService.Spending s = spending.spending(anisha.id(), 30);
        assertThat(s.spent()).as("own-account moves are not spending").isEqualByComparingTo("750.00");
        assertThat(s.categories()).singleElement().satisfies(t -> {
            assertThat(t.category()).isEqualTo("Food & dining");
            assertThat(t.ai()).isTrue();
        });
        assertThat(s.received()).isEqualByComparingTo("10000.00");
    }

    @Test
    @DisplayName("The assistant keeps a transfer draft only if every part checks out, and never moves money")
    void draftsAreValidated() {
        Actor anisha = data.customer("CUSTOMER");
        Actor friend = data.customer("CUSTOMER");
        Actor stranger = data.customer("CUSTOMER");
        long savings = data.fundedAccount(anisha, "2000.00");
        long theirs = data.account(friend);
        long strangers = data.account(stranger);
        beneficiary(anisha, theirs, "Biswanath · rent");

        llm.script.add(m -> draftJson(savings, theirs, "500.00"));
        AssistantService.Reply ok = assistant.ask(anisha, List.of(new AssistantService.Turn("user", "Send 500 to Biswanath for dinner")));
        assertThat(ok.draft()).isNotNull();
        assertThat(ok.draft().toLabel()).startsWith("Biswanath · rent");
        assertThat(ok.draft().amount()).isEqualByComparingTo("500.00");
        assertThat(data.balance(savings)).as("a draft moves nothing").isEqualByComparingTo("2000.00");

        llm.script.add(m -> draftJson(savings, strangers, "500.00"));
        assertThat(assistant.ask(anisha, List.of(new AssistantService.Turn("user", "Pay the stranger"))).draft())
                .as("not a beneficiary").isNull();

        llm.script.add(m -> draftJson(savings, theirs, "99999.00"));
        assertThat(assistant.ask(anisha, List.of(new AssistantService.Turn("user", "Send everything and more"))).draft())
                .as("more than the balance").isNull();

        // The stored context is the signed-in customer's only.
        String context = llm.calls.getFirst().get(1).content();
        assertThat(context).contains("\"accounts\"").contains("\"id\":" + savings + ",")
                .doesNotContain("\"id\":" + strangers + ",").doesNotContain("\"accountId\":" + strangers + ",");
        assertThat(data.count("SELECT count(*) FROM ai_context WHERE customer_id = ?", anisha.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("Each person gets a daily allowance; staff can't use the customer assistant")
    void quotaAndRoles() {
        Actor anisha = data.customer("CUSTOMER");
        data.fundedAccount(anisha, "100.00");
        for (int i = 0; i < 3; i++) {
            llm.script.add(m -> "{\"answer\": \"Your balance is ₹100.00\", \"action\": null, \"suggestions\": []}");
            assertThat(assistant.ask(anisha, List.of(new AssistantService.Turn("user", "Balance?"))).remainingToday()).isEqualTo(2 - i);
        }
        assertThatThrownBy(() -> assistant.ask(anisha, List.of(new AssistantService.Turn("user", "Balance?"))))
                .isInstanceOf(AiException.class).satisfies(e -> assertThat(((AiException) e).code()).isEqualTo("ai-quota"));

        Actor admin = data.customer("ADMIN");
        assertThatThrownBy(() -> assistant.ask(admin, List.of(new AssistantService.Turn("user", "Hi"))))
                .isInstanceOf(ApiException.class).satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("customers-only"));
    }

    @Test
    @DisplayName("A fraud review is stored, normalised, audited, and built from facts without names")
    void fraudReview() {
        Actor customer = data.customer("CUSTOMER");
        Actor friend = data.customer("CUSTOMER");
        long acct = data.fundedAccount(customer, "50000.00");
        long theirs = data.account(friend);
        beneficiary(customer, theirs, "Friend");
        payments.transfer(customer, "ai-fraud-1", new TransferCommand(acct, theirs, new BigDecimal("40000.00"), "Car"));
        long flag = jdbc.sql("INSERT INTO fraud_flags (transaction_id, rule_code, detail) VALUES (:t, 'AMOUNT_THRESHOLD', '{}') RETURNING id")
                .param("t", lastTransferFrom(acct)).query(Long.class).single();
        Actor admin = data.customer("ADMIN");

        llm.script.add(m -> "{\"summary\": \"Large first payment to a new payee.\", \"recommendation\": \"maybe\", \"confidence\": \"high\", \"reasons\": [\"First payment to this payee\"]}");
        FraudReviewService.Review r = reviews.generate(admin, flag);

        assertThat(r.recommendation()).as("unknown values fall back to REVIEW").isEqualTo("REVIEW");
        assertThat(r.confidence()).isEqualTo("HIGH");
        assertThat(r.reasons()).containsExactly("First payment to this payee");
        assertThat(reviews.find(flag)).isPresent();
        assertThat(data.count("SELECT count(*) FROM audit_logs WHERE action = 'AI.FRAUD_REVIEW' AND entity_id = ?", Long.toString(flag))).isEqualTo(1);
        assertThat(llm.calls.getFirst().get(1).content()).contains("AMOUNT_THRESHOLD").doesNotContain("Test User");
    }

    private String draftJson(long from, long to, String amount) {
        return "{\"answer\": \"Here's a draft.\", \"action\": {\"type\": \"transfer_draft\", \"fromAccountId\": " + from
                + ", \"toAccountId\": " + to + ", \"amount\": \"" + amount + "\", \"reference\": \"Dinner\"}, \"suggestions\": []}";
    }
}
