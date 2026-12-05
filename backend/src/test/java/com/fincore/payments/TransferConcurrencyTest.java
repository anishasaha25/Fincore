package com.fincore.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.Concurrently;
import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.payments.PaymentService.Outcome;
import com.fincore.payments.PaymentService.TransferCommand;
import java.math.BigDecimal;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class TransferConcurrencyTest extends PostgresIntegrationTest {
    @Autowired PaymentService payments;
    @Autowired TestData data;

    @Test
    @DisplayName("100 parallel transfers in all directions keep every balance exact, with no deadlocks")
    void hundredParallelTransfersConserveMoney() throws Exception {
        Actor owner = data.customer("CUSTOMER");
        long[] acc = { data.fundedAccount(owner, "10000.00"), data.fundedAccount(owner, "10000.00"), data.fundedAccount(owner, "10000.00") };
        Random rnd = new Random(42);
        long[][] pairs = new long[100][];
        BigDecimal[] amounts = new BigDecimal[100];
        for (int i = 0; i < 100; i++) {
            int a = rnd.nextInt(3), b = (a + 1 + rnd.nextInt(2)) % 3;   // includes A→B and B→A: opposite lock orders
            pairs[i] = new long[] { acc[a], acc[b] };
            amounts[i] = BigDecimal.valueOf(100 + rnd.nextInt(90_000), 2); // 1.00 .. 900.99
        }

        long started = System.nanoTime();
        List<Outcome> out = Concurrently.run(100, i -> () ->
                payments.transfer(owner, "k-" + UUID.randomUUID(), new TransferCommand(pairs[i][0], pairs[i][1], amounts[i], "load")));
        long ms = (System.nanoTime() - started) / 1_000_000;

        long ok = out.stream().filter(o -> o.status() == 201).count();
        long failed = out.stream().filter(o -> o.status() == 422).count();
        System.out.printf("[evidence] 100 parallel transfers: %d succeeded, %d rejected, %d ms%n", ok, failed, ms);

        assertThat(ok + failed).isEqualTo(100);
        BigDecimal total = BigDecimal.ZERO;
        for (long id : acc) {
            assertThat(data.balance(id)).as("cached balance equals ledger for %d", id).isEqualByComparingTo(data.ledgerBalance(id));
            assertThat(data.balance(id).signum()).isGreaterThanOrEqualTo(0);
            total = total.add(data.balance(id));
        }
        assertThat(total).as("money is conserved").isEqualByComparingTo("30000.00");
        assertThat(data.count("SELECT count(*) FROM ledger_entries le JOIN transactions t ON t.id = le.transaction_id WHERE t.kind = 'TRANSFER' AND t.source_account_id IN (?, ?, ?)", acc[0], acc[1], acc[2]))
                .isEqualTo(ok * 2);
        assertThat(data.count("SELECT count(*) FROM transactions WHERE status IN ('INITIATED','VALIDATED','PROCESSING') AND source_account_id IN (?, ?, ?)", acc[0], acc[1], acc[2]))
                .as("no payment left in a non-terminal state").isZero();
    }

    @Test
    @DisplayName("Overdraft race: 10 concurrent debits of 300 from a 1,000 balance, exactly 3 succeed")
    void overdraftRaceIsRejected() throws Exception {
        Actor owner = data.customer("CUSTOMER");
        long a = data.fundedAccount(owner, "1000.00");
        long b = data.account(owner);

        List<Outcome> out = Concurrently.run(10, i -> () ->
                payments.transfer(owner, "od-" + UUID.randomUUID(), new TransferCommand(a, b, new BigDecimal("300.00"), null)));

        assertThat(out.stream().filter(o -> o.status() == 201)).hasSize(3);
        assertThat(out.stream().filter(o -> o.status() == 422 && o.body().contains("INSUFFICIENT_FUNDS"))).hasSize(7);
        assertThat(data.balance(a)).isEqualByComparingTo("100.00");
        assertThat(data.balance(b)).isEqualByComparingTo("900.00");
        assertThat(data.ledgerBalance(a)).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("Daily limit race: concurrent transfers cannot jointly exceed the limit")
    void dailyLimitHoldsUnderConcurrency() throws Exception {
        Actor owner = data.customer("CUSTOMER");
        long a = data.fundedAccount(owner, "10000.00");
        long b = data.account(owner);
        data.setLimits(a, "1000.00", "1000.00");

        List<Outcome> out = Concurrently.run(10, i -> () ->
                payments.transfer(owner, "dl-" + UUID.randomUUID(), new TransferCommand(a, b, new BigDecimal("300.00"), null)));

        assertThat(out.stream().filter(o -> o.status() == 201)).hasSize(3);
        assertThat(out.stream().filter(o -> o.body().contains("DAILY_LIMIT_EXCEEDED"))).hasSize(7);
        assertThat(data.balance(b)).isEqualByComparingTo("900.00");
    }

    @Test
    @DisplayName("Ledger invariant: across the whole database, total debits equal total credits")
    void ledgerIsBalancedGlobally() {
        assertThat(data.count("""
                SELECT count(*) FROM (
                  SELECT transaction_id FROM ledger_entries GROUP BY transaction_id
                  HAVING SUM(CASE direction WHEN 'DEBIT' THEN amount ELSE -amount END) <> 0 OR count(*) <> 2
                ) unbalanced"""))
                .isZero();
    }
}
