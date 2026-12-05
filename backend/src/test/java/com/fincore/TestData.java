package com.fincore;

import com.fincore.banking.AccountRepository;
import com.fincore.common.Actor;
import com.fincore.payments.PaymentService;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Builds isolated fixtures: every test gets its own customers and accounts. */
@Component
public class TestData {
    private static final AtomicInteger SEQ = new AtomicInteger();
    private final JdbcClient jdbc;
    private final AccountRepository accounts;
    private final PaymentService payments;

    public TestData(JdbcClient jdbc, AccountRepository accounts, PaymentService payments) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.payments = payments;
    }

    public Actor customer(String role) {
        long id = jdbc.sql("INSERT INTO customers (email, password_hash, full_name, role) VALUES (:e, '{noop}x', 'Test User', :r) RETURNING id")
                .param("e", "user" + SEQ.incrementAndGet() + "-" + UUID.randomUUID() + "@test.local").param("r", role)
                .query(Long.class).single();
        return new Actor(id, role);
    }

    public long account(Actor owner) {
        return accounts.insert(owner.id(), "SAVINGS", "INR").id();
    }

    public long fundedAccount(Actor owner, String amount) {
        long id = account(owner);
        payments.deposit(customer("ADMIN"), "seed-" + UUID.randomUUID(), id, new BigDecimal(amount), "seed");
        return id;
    }

    public BigDecimal balance(long accountId) {
        return jdbc.sql("SELECT balance FROM accounts WHERE id = :id").param("id", accountId).query(BigDecimal.class).single();
    }

    /** Balance recomputed from the ledger: credits minus debits. */
    public BigDecimal ledgerBalance(long accountId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END), 0)
                FROM ledger_entries WHERE account_id = :id
                """).param("id", accountId).query(BigDecimal.class).single();
    }

    public long count(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) spec = spec.param(i + 1, params[i]);
        return spec.query(Long.class).single();
    }

    public void setLimits(long accountId, String daily, String perTxn) {
        accounts.upsertLimits(accountId, new AccountRepository.Limits(new BigDecimal(daily), new BigDecimal(perTxn)));
    }
}
