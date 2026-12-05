package com.fincore.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fincore.banking.AccountRepository;
import com.fincore.banking.BankingProperties;
import com.fincore.common.Actor;
import com.fincore.common.Money;
import com.fincore.events.EventEnvelope;
import com.fincore.events.EventHandler;
import com.fincore.invest.PortfolioService;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The assistant's view of one customer: a compact JSON snapshot of balances, payees, spending,
 * recent activity and investments, stored in {@code ai_context}.
 *
 * <p>A question reuses the stored snapshot, so answering needs one model request and no tool
 * round-trips. Payment and order events mark the owners' snapshots stale, and the next question
 * rebuilds them; a snapshot older than {@link #MAX_AGE} is rebuilt anyway so prices stay current.
 */
@Component
public class AssistantContext implements EventHandler {
    static final Duration MAX_AGE = Duration.ofMinutes(15);

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final AccountRepository accounts;
    private final PortfolioService portfolio;
    private final SpendingService spending;
    private final BankingProperties banking;

    public AssistantContext(JdbcClient jdbc, ObjectMapper mapper, AccountRepository accounts, PortfolioService portfolio,
                            SpendingService spending, BankingProperties banking) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.accounts = accounts;
        this.portfolio = portfolio;
        this.spending = spending;
        this.banking = banking;
    }

    @Override
    public String name() { return "assistant-context"; }

    @Override
    public boolean accepts(String type) { return type.startsWith("payment.") || "order.filled".equals(type); }

    /** Marks every customer the event touched as stale. Idempotent. */
    @Override
    public void handle(EventEnvelope e) {
        Set<Long> ids = new HashSet<>();
        parseLong(e.aggregateId()).ifPresent(ids::add);
        try {
            JsonNode p = mapper.readTree(e.payload());
            for (String f : List.of("sourceAccountId", "destAccountId", "accountId")) {
                if (p.hasNonNull(f)) ids.add(p.get(f).asLong());
            }
        } catch (IOException ignored) {
            // the aggregate id alone still covers the paying account
        }
        if (ids.isEmpty()) return;
        jdbc.sql("UPDATE ai_context SET stale = true WHERE customer_id IN (SELECT customer_id FROM accounts WHERE id IN (:ids))")
                .param("ids", ids).update();
    }

    /** The stored snapshot when fresh, else a rebuilt and re-stored one. */
    public JsonNode snapshot(Actor actor) {
        record Stored(String snapshot, boolean stale, OffsetDateTime builtAt) {}
        Optional<Stored> s = jdbc.sql("SELECT snapshot::text AS snapshot, stale, built_at FROM ai_context WHERE customer_id = :c")
                .param("c", actor.id()).query(Stored.class).optional();
        if (s.isPresent() && !s.get().stale() && s.get().builtAt().isAfter(OffsetDateTime.now().minus(MAX_AGE))) {
            try {
                return mapper.readTree(s.get().snapshot());
            } catch (IOException ignored) {
                // fall through and rebuild
            }
        }
        ObjectNode fresh = build(actor);
        jdbc.sql("""
                INSERT INTO ai_context (customer_id, snapshot, stale, built_at) VALUES (:c, CAST(:s AS jsonb), false, now())
                ON CONFLICT (customer_id) DO UPDATE SET snapshot = EXCLUDED.snapshot, stale = false, built_at = now()
                """).param("c", actor.id()).param("s", fresh.toString()).update();
        return fresh;
    }

    ObjectNode build(Actor actor) {
        long c = actor.id();
        String zone = banking.businessZone().getId();
        ObjectNode root = mapper.createObjectNode();
        String name = jdbc.sql("SELECT full_name FROM customers WHERE id = :c").param("c", c).query(String.class).single();
        root.put("firstName", name.split(" ")[0]);
        root.put("asOf", ZonedDateTime.now(banking.businessZone()).withNano(0).toString());

        ArrayNode accts = root.putArray("accounts");
        for (AccountRepository.Account a : accounts.byCustomer(c)) {
            var limits = accounts.limits(a.id()).orElse(new AccountRepository.Limits(banking.defaultDailyLimit(), banking.defaultPerTxnLimit()));
            accts.addObject().put("id", a.id()).put("kind", a.kind()).put("last4", last4(a.number()))
                    .put("balance", Money.of(a.balance())).put("status", a.status())
                    .put("dailyLimit", limits.dailyLimit()).put("perTransferLimit", limits.perTxnLimit());
        }

        record Bene(long accountId, String nickname, String number) {}
        ArrayNode benes = root.putArray("beneficiaries");
        jdbc.sql("SELECT b.account_id, b.nickname, a.number FROM beneficiaries b JOIN accounts a ON a.id = b.account_id WHERE b.customer_id = :c ORDER BY b.nickname")
                .param("c", c).query(Bene.class).list()
                .forEach(b -> benes.addObject().put("accountId", b.accountId()).put("nickname", b.nickname()).put("last4", last4(b.number())));

        ObjectNode sp = root.putObject("spendingLast30Days");
        SpendingService.Spending s30 = spending.spending(c, 30);
        sp.put("spent", s30.spent()).put("previous30DaysSpent", s30.previousSpent()).put("received", s30.received());
        ArrayNode byCat = sp.putArray("byCategory");
        s30.categories().forEach(t -> byCat.addObject().put("category", t.category()).put("amount", t.amount()).put("previous30Days", t.previous()));

        record Month(String month, BigDecimal moneyIn, BigDecimal moneyOut) {}
        ArrayNode months = root.putArray("monthlyTotals");
        jdbc.sql("""
                SELECT to_char(date_trunc('month', le.created_at AT TIME ZONE :z), 'YYYY-MM') AS month,
                       COALESCE(SUM(le.amount) FILTER (WHERE le.direction = 'CREDIT'), 0) AS money_in,
                       COALESCE(SUM(le.amount) FILTER (WHERE le.direction = 'DEBIT'), 0) AS money_out
                FROM ledger_entries le
                JOIN accounts mine ON mine.id = le.account_id AND mine.customer_id = :c
                JOIN transactions t ON t.id = le.transaction_id
                JOIN accounts other ON other.id = CASE WHEN le.direction = 'DEBIT' THEN t.dest_account_id ELSE t.source_account_id END
                WHERE other.customer_id <> :c AND le.created_at >= date_trunc('month', now()) - interval '5 months'
                GROUP BY 1 ORDER BY 1
                """).param("c", c).param("z", zone).query(Month.class).list()
                .forEach(m -> months.addObject().put("month", m.month()).put("moneyIn", Money.of(m.moneyIn())).put("moneyOut", Money.of(m.moneyOut())));

        record Line(String date, String account, String direction, BigDecimal amount, String counterparty, String reference,
                    String category, String status) {}
        // Thirty rows dominate the prompt, so they go as a table: key names once, not thirty times.
        // That keeps a question near 2,500 tokens, inside the free tier's per-minute token budget.
        ObjectNode recentTable = root.putObject("recentTransactions");
        ArrayNode columns = recentTable.putArray("columns");
        for (String col : List.of("date", "account", "direction", "amount", "counterparty", "category", "reference", "status")) columns.add(col);
        ArrayNode recent = recentTable.putArray("rows");
        jdbc.sql("""
                SELECT to_char(le.created_at AT TIME ZONE :z, 'YYYY-MM-DD') AS date, right(mine.number, 4) AS account, le.direction, le.amount,
                       CASE WHEN other.kind = 'SYSTEM' THEN CASE other.number WHEN 'SYS-BROKER-INR' THEN 'Brokerage (share trade)' ELSE 'Cash deposit' END
                            WHEN other.customer_id = :c THEN 'Own account ' || right(other.number, 4)
                            ELSE split_part(oc.full_name, ' ', 1) || ' (account ' || right(other.number, 4) || ')' END AS counterparty,
                       t.reference, COALESCE(cat.category, 'Uncategorised') AS category, t.status
                FROM ledger_entries le
                JOIN accounts mine ON mine.id = le.account_id AND mine.customer_id = :c
                JOIN transactions t ON t.id = le.transaction_id
                JOIN accounts other ON other.id = CASE WHEN le.direction = 'DEBIT' THEN t.dest_account_id ELSE t.source_account_id END
                JOIN customers oc ON oc.id = other.customer_id
                LEFT JOIN txn_categories cat ON cat.transaction_id = t.id
                ORDER BY le.id DESC
                LIMIT 30
                """).param("c", c).param("z", zone).query(Line.class).list()
                .forEach(l -> recent.addArray().add(l.date()).add(l.account())
                        .add("DEBIT".equals(l.direction()) ? "out" : "in").add(Money.of(l.amount()))
                        .add(l.counterparty()).add(l.category()).add(l.reference())
                        .add("SUCCESS".equals(l.status()) ? "settled" : l.status().toLowerCase(Locale.ROOT)));

        PortfolioService.Portfolio p = portfolio.portfolio(actor);
        ObjectNode inv = root.putObject("investments");
        inv.put("marketValue", p.marketValue()).put("invested", p.costBasis()).put("unrealizedPnl", p.unrealized())
                .put("unrealizedPct", p.unrealizedPct()).put("realizedPnl", p.realized()).put("changeToday", p.dayChange());
        ArrayNode holdings = inv.putArray("holdings");
        new ArrayList<>(p.holdings()).stream()
                .filter(h -> h.quantity().signum() > 0)
                .sorted(Comparator.comparing(PortfolioService.Holding::marketValue).reversed())
                .forEach(h -> holdings.addObject().put("symbol", h.symbol()).put("name", h.name()).put("sector", h.sector())
                        .put("quantity", h.quantity()).put("marketValue", h.marketValue()).put("unrealizedPnl", h.unrealized())
                        .put("unrealizedPct", h.unrealizedPct()).put("changeToday", h.dayChange()));
        return root;
    }

    static String last4(String number) { return number.length() > 4 ? number.substring(number.length() - 4) : number; }

    private static Optional<Long> parseLong(String s) {
        try {
            return Optional.of(Long.parseLong(s));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
