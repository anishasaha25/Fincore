package com.fincore.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fincore.Concurrently;
import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.payments.PaymentService.Outcome;
import com.fincore.payments.PaymentService.TransferCommand;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class IdempotencyTest extends PostgresIntegrationTest {
    @Autowired PaymentService payments;
    @Autowired TestData data;

    @Test
    @DisplayName("20 concurrent retries with one key create exactly one transaction and one ledger pair")
    void concurrentRetriesCreateOneTransaction() throws Exception {
        Actor owner = data.customer("CUSTOMER");
        long a = data.fundedAccount(owner, "50000.00");
        long b = data.account(owner);
        TransferCommand cmd = new TransferCommand(a, b, new BigDecimal("15000.00"), "rent");

        List<Outcome> out = Concurrently.run(20, i -> () -> payments.transfer(owner, "same-key-0001", cmd));

        assertThat(out).allMatch(o -> o.status() == 201);
        assertThat(out.stream().map(Outcome::body).distinct()).as("every caller gets the identical response").hasSize(1);
        assertThat(out.stream().filter(o -> !o.replayed())).hasSize(1);
        assertThat(data.count("SELECT count(*) FROM transactions WHERE source_account_id = ? AND kind = 'TRANSFER'", a)).isEqualTo(1);
        assertThat(data.count("SELECT count(*) FROM ledger_entries WHERE account_id = ?", b)).isEqualTo(1);
        assertThat(data.balance(a)).isEqualByComparingTo("35000.00");
        System.out.println("[evidence] 20 concurrent same-key requests -> 1 transaction, 19 replays");
    }

    @Test
    @DisplayName("Reusing a key with a different body is rejected and moves no money")
    void keyReuseWithDifferentBodyRejected() {
        Actor owner = data.customer("CUSTOMER");
        long a = data.fundedAccount(owner, "50000.00");
        long b = data.account(owner);
        payments.transfer(owner, "reuse-key-01", new TransferCommand(a, b, new BigDecimal("100.00"), null));

        assertThatThrownBy(() -> payments.transfer(owner, "reuse-key-01", new TransferCommand(a, b, new BigDecimal("200.00"), null)))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("idempotency-key-reused"));
        assertThat(data.balance(a)).isEqualByComparingTo("49900.00");
    }

    @Test
    @DisplayName("A failed payment is recorded once and its failure is replayed on retry")
    void failureIsReplayed() {
        Actor owner = data.customer("CUSTOMER");
        long a = data.fundedAccount(owner, "10.00");
        long b = data.account(owner);
        TransferCommand cmd = new TransferCommand(a, b, new BigDecimal("50.00"), null);

        Outcome first = payments.transfer(owner, "fail-key-001", cmd);
        Outcome retry = payments.transfer(owner, "fail-key-001", cmd);

        assertThat(first.status()).isEqualTo(422);
        assertThat(first.body()).contains("INSUFFICIENT_FUNDS");
        assertThat(retry.replayed()).isTrue();
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(data.count("SELECT count(*) FROM transactions WHERE source_account_id = ? AND status = 'FAILED'", a)).isEqualTo(1);
    }

    @Test
    @DisplayName("Keys are scoped per customer: two customers may use the same key")
    void keysAreScopedPerCustomer() {
        Actor c1 = data.customer("CUSTOMER");
        Actor c2 = data.customer("CUSTOMER");
        long a1 = data.fundedAccount(c1, "100.00"), b1 = data.account(c1);
        long a2 = data.fundedAccount(c2, "100.00"), b2 = data.account(c2);
        assertThat(payments.transfer(c1, "shared-key-1", new TransferCommand(a1, b1, BigDecimal.TEN, null)).replayed()).isFalse();
        assertThat(payments.transfer(c2, "shared-key-1", new TransferCommand(a2, b2, BigDecimal.TEN, null)).replayed()).isFalse();
    }
}
