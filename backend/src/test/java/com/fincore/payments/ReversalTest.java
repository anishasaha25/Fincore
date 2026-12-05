package com.fincore.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fincore.Concurrently;
import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.Json;
import com.fincore.payments.PaymentService.TransferCommand;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class ReversalTest extends PostgresIntegrationTest {
    @Autowired PaymentService payments;
    @Autowired TestData data;
    @Autowired Json json;
    @Autowired JdbcClient jdbc;

    private UUID transfer(Actor owner, long a, long b, String amount) {
        var o = payments.transfer(owner, "rv-" + UUID.randomUUID(), new TransferCommand(a, b, new BigDecimal(amount), null));
        assertThat(o.status()).isEqualTo(201);
        return UUID.fromString(json.read(o.body(), java.util.Map.class).get("id").toString());
    }

    @Test
    @DisplayName("Reversal posts compensating entries, restores balances and leaves the original rows intact")
    void reversalCompensates() {
        Actor owner = data.customer("CUSTOMER");
        Actor admin = data.customer("ADMIN");
        long a = data.fundedAccount(owner, "1000.00");
        long b = data.account(owner);
        UUID id = transfer(owner, a, b, "250.00");

        var rev = payments.reverse(admin, id, "customer dispute");

        assertThat(rev.kind()).isEqualTo("REVERSAL");
        assertThat(rev.reverses()).isEqualTo(id);
        assertThat(payments.get(admin, id).status()).isEqualTo("REVERSED");
        assertThat(data.balance(a)).isEqualByComparingTo("1000.00");
        assertThat(data.balance(b)).isEqualByComparingTo("0.00");
        assertThat(data.count("SELECT count(*) FROM ledger_entries WHERE transaction_id = ?", id)).isEqualTo(2);
        assertThat(data.count("SELECT count(*) FROM ledger_entries WHERE transaction_id = ?", rev.id())).isEqualTo(2);
        assertThat(data.count("SELECT count(*) FROM audit_logs WHERE action = 'PAYMENT.REVERSE' AND entity_id = ?", id.toString())).isEqualTo(1);
        assertThat(payments.get(admin, id).history()).extracting(TransactionRepository.StatusChange::toStatus)
                .containsExactly("INITIATED", "VALIDATED", "PROCESSING", "SUCCESS", "REVERSED");
    }

    @Test
    @DisplayName("Two concurrent reversals of one payment: exactly one wins")
    void doubleReversalRejected() throws Exception {
        Actor owner = data.customer("CUSTOMER");
        Actor admin = data.customer("ADMIN");
        long a = data.fundedAccount(owner, "1000.00");
        long b = data.account(owner);
        UUID id = transfer(owner, a, b, "400.00");

        List<String> out = Concurrently.run(2, i -> () -> {
            try {
                payments.reverse(admin, id, "dup");
                return "ok";
            } catch (ApiException e) {
                return e.code();
            }
        });
        assertThat(out).containsExactlyInAnyOrder("ok", "already-reversed");
        assertThat(data.balance(a)).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("Reversal is refused when the payee has already spent the funds")
    void reversalNeedsFunds() {
        Actor owner = data.customer("CUSTOMER");
        Actor admin = data.customer("ADMIN");
        long a = data.fundedAccount(owner, "1000.00");
        long b = data.account(owner);
        long c = data.account(owner);
        UUID id = transfer(owner, a, b, "500.00");
        transfer(owner, b, c, "450.00");

        assertThatThrownBy(() -> payments.reverse(admin, id, "late"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("insufficient-funds-for-reversal"));
    }

    @Test
    @DisplayName("Ledger entries and audit rows are append-only at the database level")
    void appendOnly() {
        // Row-level triggers fire only when rows match, so create a ledger pair and audit rows first.
        Actor owner = data.customer("CUSTOMER");
        long a = data.fundedAccount(owner, "100.00");
        UUID id = transfer(owner, a, data.account(owner), "10.00");

        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_entries SET amount = amount + 1 WHERE transaction_id = :t").param("t", id).update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_entries WHERE transaction_id = :t").param("t", id).update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_logs WHERE entity_id = :t").param("t", id.toString()).update())
                .hasMessageContaining("append-only");
    }

    @Test
    @DisplayName("CHECK constraint blocks a negative customer balance even if application logic is bypassed")
    void checkConstraintIsLastLineOfDefence() {
        Actor owner = data.customer("CUSTOMER");
        long a = data.account(owner);
        assertThatThrownBy(() -> jdbc.sql("UPDATE accounts SET balance = -1 WHERE id = :id").param("id", a).update())
                .hasMessageContaining("ck_accounts_non_negative");
    }
}
