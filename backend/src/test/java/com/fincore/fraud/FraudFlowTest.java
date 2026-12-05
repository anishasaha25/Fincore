package com.fincore.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.events.EventEnvelope;
import com.fincore.events.OutboxRelay;
import com.fincore.payments.PaymentService;
import com.fincore.payments.PaymentService.TransferCommand;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class FraudFlowTest extends PostgresIntegrationTest {
    @Autowired PaymentService payments;
    @Autowired TestData data;
    @Autowired JdbcClient jdbc;
    @Autowired OutboxRelay relay;
    @Autowired FraudEngine engine;

    private UUID send(Actor who, long from, long to, String amount) {
        var o = payments.transfer(who, "f-" + UUID.randomUUID(), new TransferCommand(from, to, new BigDecimal(amount), null));
        assertThat(o.status()).isEqualTo(201);
        return UUID.fromString(o.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    }

    private List<String> rulesFor(UUID txn) {
        // The scheduled relay may have claimed the event first, so wait until nothing is left to publish.
        long deadline = System.currentTimeMillis() + 10_000;
        do {
            relay.drainOnce(1000);
        } while (data.count("SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND dead_at IS NULL") > 0
                && System.currentTimeMillis() < deadline);
        return jdbc.sql("SELECT rule_code FROM fraud_flags WHERE transaction_id = :t ORDER BY rule_code").param("t", txn).query(String.class).list();
    }

    @Test
    @DisplayName("Large transfer to a beneficiary added minutes ago is flagged after the commit")
    void newBeneficiaryLarge() {
        Actor a = data.customer("CUSTOMER"), b = data.customer("CUSTOMER");
        long from = data.fundedAccount(a, "90000.00"), to = data.account(b);
        jdbc.sql("INSERT INTO beneficiaries (customer_id, account_id, nickname) VALUES (:c, :a, 'new')").param("c", a.id()).param("a", to).update();
        UUID t = send(a, from, to, "60000.00");
        assertThat(rulesFor(t)).contains("NEW_BENE_LARGE");
    }

    @Test
    @DisplayName("Seventh transfer within 60 s trips the velocity rule (Redis-style sliding window)")
    void velocity() {
        Actor a = data.customer("CUSTOMER");
        long from = data.fundedAccount(a, "10000.00"), to = data.account(a);
        UUID last = null;
        for (int i = 0; i < 7; i++) last = send(a, from, to, "10.00");
        assertThat(rulesFor(last)).contains("VELOCITY");
    }

    @Test
    @DisplayName("Amount threshold is read from the database and can be changed without a deploy")
    void thresholdIsConfigurable() {
        Actor a = data.customer("CUSTOMER");
        long from = data.fundedAccount(a, "90000.00"), to = data.account(a);
        jdbc.sql("UPDATE fraud_rules SET params = '{\"amount\": \"5000.00\"}' WHERE code = 'AMOUNT_THRESHOLD'").update();
        try {
            assertThat(rulesFor(send(a, from, to, "6000.00"))).contains("AMOUNT_THRESHOLD");
            assertThat(rulesFor(send(a, from, to, "4000.00"))).doesNotContain("AMOUNT_THRESHOLD");
        } finally {
            jdbc.sql("UPDATE fraud_rules SET params = '{\"amount\": \"200000.00\"}' WHERE code = 'AMOUNT_THRESHOLD'").update();
        }
    }

    @Test
    @DisplayName("Redelivered event is a no-op: no duplicate flags")
    void idempotentConsumer() {
        Actor a = data.customer("CUSTOMER"), b = data.customer("CUSTOMER");
        long from = data.fundedAccount(a, "90000.00"), to = data.account(b);
        jdbc.sql("INSERT INTO beneficiaries (customer_id, account_id, nickname) VALUES (:c, :a, 'x')").param("c", a.id()).param("a", to).update();
        UUID t = send(a, from, to, "70000.00");
        relay.drainOnce(1000);
        record Row(UUID id, String aggregateId, String eventType, String payload) {}
        Row r = jdbc.sql("SELECT id, aggregate_id, event_type, payload::text AS payload FROM outbox_events WHERE payload->>'transactionId' = :t")
                .param("t", t.toString()).query(Row.class).single();
        long before = jdbc.sql("SELECT count(*) FROM fraud_flags WHERE transaction_id = :t").param("t", t).query(Long.class).single();
        engine.handle(new EventEnvelope(r.id(), r.aggregateId(), r.eventType(), r.payload(), null));
        engine.handle(new EventEnvelope(r.id(), r.aggregateId(), r.eventType(), r.payload(), null));
        assertThat(jdbc.sql("SELECT count(*) FROM fraud_flags WHERE transaction_id = :t").param("t", t).query(Long.class).single()).isEqualTo(before);
        assertThat(before).isPositive();
    }
}
