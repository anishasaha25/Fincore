package com.fincore.ai;

import com.fincore.common.Money;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Where a customer's money went, by category, compared with the period before. Spending is
 * money leaving their accounts for someone else; moves between their own accounts don't count.
 */
@Service
public class SpendingService {
    public record CategoryTotal(String category, BigDecimal amount, BigDecimal previous, long count, boolean ai) {}
    public record Spending(int days, BigDecimal spent, BigDecimal previousSpent, BigDecimal received,
                           List<CategoryTotal> categories, long uncategorised, boolean aiEnabled) {}
    public record Category(String category, String source) {}

    private final JdbcClient jdbc;
    private final LlmClient llm;

    public SpendingService(JdbcClient jdbc, LlmClient llm) {
        this.jdbc = jdbc;
        this.llm = llm;
    }

    public Spending spending(long customerId, int days) {
        record Row(String category, String direction, BigDecimal amount, BigDecimal previous, long count, boolean ai) {}
        List<Row> rows = jdbc.sql("""
                SELECT COALESCE(cat.category, 'Uncategorised') AS category, le.direction,
                       COALESCE(SUM(le.amount) FILTER (WHERE le.created_at >= now() - make_interval(days => CAST(:d AS int))), 0) AS amount,
                       COALESCE(SUM(le.amount) FILTER (WHERE le.created_at <  now() - make_interval(days => CAST(:d AS int))), 0) AS previous,
                       COUNT(*) FILTER (WHERE le.created_at >= now() - make_interval(days => CAST(:d AS int))) AS count,
                       COALESCE(bool_or(cat.source = 'AI'), false) AS ai
                FROM ledger_entries le
                JOIN accounts mine ON mine.id = le.account_id AND mine.customer_id = :c
                JOIN transactions t ON t.id = le.transaction_id
                JOIN accounts other ON other.id = CASE WHEN le.direction = 'DEBIT' THEN t.dest_account_id ELSE t.source_account_id END
                LEFT JOIN txn_categories cat ON cat.transaction_id = t.id
                WHERE le.created_at >= now() - make_interval(days => CAST(:d AS int) * 2)
                  AND other.customer_id <> :c
                GROUP BY 1, 2
                """).param("c", customerId).param("d", days).query(Row.class).list();

        List<CategoryTotal> spending = rows.stream()
                .filter(r -> "DEBIT".equals(r.direction()) && r.amount().add(r.previous()).signum() > 0)
                .map(r -> new CategoryTotal(r.category(), Money.of(r.amount()), Money.of(r.previous()), r.count(), r.ai()))
                .sorted(Comparator.comparing(CategoryTotal::amount).reversed().thenComparing(CategoryTotal::previous, Comparator.reverseOrder()))
                .toList();
        BigDecimal spent = spending.stream().map(CategoryTotal::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal before = spending.stream().map(CategoryTotal::previous).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal received = rows.stream().filter(r -> "CREDIT".equals(r.direction())).map(Row::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        long uncategorised = spending.stream().filter(c -> c.category().equals("Uncategorised")).mapToLong(CategoryTotal::count).sum();
        return new Spending(days, Money.of(spent), Money.of(before), Money.of(received), spending, uncategorised, llm.enabled());
    }

    /** Categories for a set of transactions, for list views. */
    public Map<UUID, Category> categories(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        record Row(UUID transactionId, String category, String source) {}
        return jdbc.sql("SELECT transaction_id, category, source FROM txn_categories WHERE transaction_id IN (:ids)")
                .param("ids", ids).query(Row.class).list().stream()
                .collect(Collectors.toMap(Row::transactionId, r -> new Category(r.category(), r.source())));
    }
}
