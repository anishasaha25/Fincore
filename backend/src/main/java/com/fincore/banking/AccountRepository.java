package com.fincore.banking;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {
    public record Account(long id, long customerId, String number, String kind, String currency,
                          BigDecimal balance, String status, OffsetDateTime createdAt) {
        public boolean isSystem() { return "SYSTEM".equals(kind); }
        public boolean isActive() { return "ACTIVE".equals(status); }
    }

    /** A ledger line enriched with what a person needs to recognise it. */
    public record Entry(long id, UUID transactionId, String ref, String kind, String status, String direction,
                        BigDecimal amount, BigDecimal balanceAfter, String counterparty, String reference,
                        OffsetDateTime createdAt, String category, String categorySource) {}

    private static final String COLS = "id, customer_id, number, kind, currency, balance, status, created_at";
    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Account insert(long customerId, String kind, String currency) {
        return jdbc.sql("""
                INSERT INTO accounts (customer_id, number, kind, currency)
                VALUES (:c, 'FC' || nextval('account_number_seq'), :k, :cur)
                RETURNING """ + " " + COLS)
                .param("c", customerId).param("k", kind).param("cur", currency)
                .query(Account.class).single();
    }

    public Optional<Account> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM accounts WHERE id = :id").param("id", id).query(Account.class).optional();
    }

    public Optional<Account> findByNumber(String number) {
        return jdbc.sql("SELECT " + COLS + " FROM accounts WHERE number = :n AND kind <> 'SYSTEM'")
                .param("n", number).query(Account.class).optional();
    }

    public List<Account> byCustomer(long customerId) {
        return jdbc.sql("SELECT " + COLS + " FROM accounts WHERE customer_id = :c ORDER BY id")
                .param("c", customerId).query(Account.class).list();
    }

    public long systemAccountId(String number) {
        return jdbc.sql("SELECT id FROM accounts WHERE kind = 'SYSTEM' AND number = :n")
                .param("n", number).query(Long.class).single();
    }

    public long systemCashAccountId(String currency) {
        return jdbc.sql("SELECT id FROM accounts WHERE kind = 'SYSTEM' AND currency = :cur ORDER BY id LIMIT 1")
                .param("cur", currency).query(Long.class).single();
    }

    /**
     * Locks the given accounts in ascending id order. Every code path that moves money calls
     * this, so two transactions can never hold locks in opposite order (no deadlock cycle).
     *
     * <p>FOR NO KEY UPDATE, not FOR UPDATE: inserting transactions/ledger rows runs FK checks
     * that take FOR KEY SHARE on these same account rows. FOR UPDATE conflicts with KEY SHARE,
     * so two transfers would each block on the other's FK lock and deadlock (caught by
     * TransferConcurrencyTest). We never change account keys, so the weaker lock is correct.
     */
    public List<Account> lockInOrder(Collection<Long> ids) {
        return jdbc.sql("SELECT " + COLS + " FROM accounts WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE")
                .param("ids", ids.stream().sorted().distinct().toList())
                .query(Account.class).list();
    }

    public BigDecimal applyDelta(long id, BigDecimal delta) {
        return jdbc.sql("UPDATE accounts SET balance = balance + :d WHERE id = :id RETURNING balance")
                .param("d", delta).param("id", id).query(BigDecimal.class).single();
    }

    /** Keyset pagination: constant cost per page regardless of history depth (uses ix_ledger_account_id). */
    public List<Entry> entries(long accountId, Long beforeId, int limit) {
        return jdbc.sql("""
                SELECT le.id, le.transaction_id, t.public_ref AS ref, t.kind, t.status, le.direction,
                       le.amount, le.balance_after,
                       CASE WHEN ca.kind = 'SYSTEM' THEN CASE ca.number WHEN 'SYS-BROKER-INR' THEN 'Brokerage' ELSE 'Cash deposit' END
                            ELSE cc.full_name || ' ··' || right(ca.number, 4) END AS counterparty,
                       t.reference, le.created_at, cat.category, cat.source AS category_source
                FROM ledger_entries le
                JOIN transactions t ON t.id = le.transaction_id
                JOIN accounts ca ON ca.id = CASE WHEN le.direction = 'DEBIT' THEN t.dest_account_id ELSE t.source_account_id END
                JOIN customers cc ON cc.id = ca.customer_id
                LEFT JOIN txn_categories cat ON cat.transaction_id = t.id
                WHERE le.account_id = :a AND (CAST(:before AS BIGINT) IS NULL OR le.id < :before)
                ORDER BY le.id DESC
                LIMIT :lim
                """)
                .param("a", accountId).param("before", beforeId).param("lim", limit)
                .query(Entry.class).list();
    }

    public record Limits(BigDecimal dailyLimit, BigDecimal perTxnLimit) {}

    public Optional<Limits> limits(long accountId) {
        return jdbc.sql("SELECT daily_limit, per_txn_limit FROM account_limits WHERE account_id = :a")
                .param("a", accountId).query(Limits.class).optional();
    }

    public void upsertLimits(long accountId, Limits l) {
        jdbc.sql("""
                INSERT INTO account_limits (account_id, daily_limit, per_txn_limit) VALUES (:a, :d, :p)
                ON CONFLICT (account_id) DO UPDATE SET daily_limit = EXCLUDED.daily_limit,
                    per_txn_limit = EXCLUDED.per_txn_limit, updated_at = now()
                """)
                .param("a", accountId).param("d", l.dailyLimit()).param("p", l.perTxnLimit()).update();
    }
}
