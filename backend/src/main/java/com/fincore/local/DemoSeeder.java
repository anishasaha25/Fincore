package com.fincore.local;

import com.fincore.banking.AccountRepository;
import com.fincore.common.Actor;
import com.fincore.common.Json;
import com.fincore.identity.CustomerRepository;
import com.fincore.invest.TradeService;
import com.fincore.payments.PaymentService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Local profile only. Seeds four months of realistic activity through the real services (so
 * every balance, ledger pair, idempotency key and audit row is genuine), then moves the
 * timestamps of seeded rows back to their intended dates so history screens have depth.
 * Demo credentials are for this local database only.
 */
@Component
@Profile("local")
@Order(20)
public class DemoSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);
    public static final String DEMO_PASSWORD = "FinCore-Demo-2026";

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final CustomerRepository customers;
    private final AccountRepository accounts;
    private final PaymentService payments;
    private final TradeService trades;
    private final Json json;
    private final TransactionTemplate tx;
    private final com.fincore.events.OutboxRelay relay;
    private final ZoneId zone = ZoneId.of("Asia/Kolkata");
    private final List<Object[]> backdate = new ArrayList<>(); // {txnId, instant}
    private int seq;

    public DemoSeeder(JdbcClient jdbc, PasswordEncoder encoder, CustomerRepository customers, AccountRepository accounts,
                      PaymentService payments, TradeService trades, Json json, TransactionTemplate tx,
                      com.fincore.events.OutboxRelay relay) {
        this.relay = relay;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.customers = customers;
        this.accounts = accounts;
        this.payments = payments;
        this.trades = trades;
        this.json = json;
        this.tx = tx;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (customers.emailExists("anisha@fincore.local")) {
            printCredentials();
            return;
        }
        log.info("seeding local demo data ...");
        relay.pause(); // screen events only after they carry their story dates
        try {
            seed();
        } finally {
            relay.resume();
        }
        printCredentials();
    }

    private void seed() {
        String hash = encoder.encode(DEMO_PASSWORD);
        Actor admin = person("admin@fincore.local", "Manasi Saha", "ADMIN", hash);
        person("auditor@fincore.local", "Sattwik Sarkar", "AUDITOR", hash);
        Actor anisha = person("anisha@fincore.local", "Anisha Saha", "CUSTOMER", hash);
        Actor biswanath = person("biswanath@fincore.local", "Biswanath Saha", "CUSTOMER", hash);
        Actor priya = person("priya@fincore.local", "Priya Nair", "CUSTOMER", hash);

        long anishaSav = open(anisha, "SAVINGS"), anishaCur = open(anisha, "CURRENT");
        long biswanathSav = open(biswanath, "SAVINGS"), priyaSav = open(priya, "SAVINGS");
        accounts.upsertLimits(anishaSav, new AccountRepository.Limits(new BigDecimal("500000.00"), new BigDecimal("300000.00")));

        deposit(admin, anishaSav, "500000.00", "Opening deposit", 120);
        deposit(admin, anishaCur, "150000.00", "Opening deposit", 120);
        deposit(admin, biswanathSav, "250000.00", "Opening deposit", 120);
        deposit(admin, priyaSav, "80000.00", "Opening deposit", 120);
        beneficiary(anisha, biswanathSav, "Biswanath · rent", 118);
        beneficiary(biswanath, anishaSav, "Anisha", 118);
        beneficiary(priya, anishaSav, "Anisha Saha", 100);

        trade(anisha, anishaSav, "INFY", "BUY", 40, 115);
        trade(anisha, anishaSav, "TCS", "BUY", 10, 112);
        trade(biswanath, biswanathSav, "SBIN", "BUY", 30, 110);
        trade(anisha, anishaSav, "HDFCBANK", "BUY", 25, 100);
        transfer(anisha, anishaSav, anishaCur, "25000.00", "Monthly budget", 100);
        deposit(admin, anishaSav, "186450.00", "Salary · Northwind Labs", 92);
        transfer(anisha, anishaSav, biswanathSav, "42000.00", "Rent September", 90);
        trade(anisha, anishaSav, "ITC", "BUY", 60, 85);
        transfer(biswanath, biswanathSav, anishaSav, "12500.00", "Trip share", 75);
        trade(anisha, anishaSav, "LT", "BUY", 5, 70);
        deposit(admin, anishaSav, "186450.00", "Salary · Northwind Labs", 62);
        transfer(anisha, anishaSav, biswanathSav, "42000.00", "Rent October", 60);
        trade(anisha, anishaSav, "INFY", "SELL", 10, 55);
        trade(biswanath, biswanathSav, "SUNPHARMA", "BUY", 12, 50);
        transfer(anisha, anishaSav, anishaCur, "25000.00", "Monthly budget", 50);
        transfer(biswanath, biswanathSav, anishaSav, "12500.00", "Concert tickets", 45);
        trade(anisha, anishaSav, "ICICIBANK", "BUY", 20, 40);
        deposit(admin, anishaSav, "186450.00", "Salary · Northwind Labs", 32);
        transfer(anisha, anishaSav, biswanathSav, "42000.00", "Rent November", 30);
        trade(anisha, anishaSav, "RELIANCE", "BUY", 8, 25);
        transfer(anisha, anishaSav, anishaCur, "25000.00", "Monthly budget", 20);
        UUID disputed = transfer(biswanath, biswanathSav, anishaSav, "12500.00", "Laptop deposit", 15);
        trade(anisha, anishaSav, "ITC", "SELL", 20, 12);
        trade(anisha, anishaSav, "BHARTIARTL", "BUY", 15, 6);
        deposit(admin, anishaSav, "186450.00", "Salary · Northwind Labs", 2);

        // Today: activity the fraud engine should catch, through the normal event path.
        transfer(priya, priyaSav, anishaSav, "95000.00", "Car payment", 0);             // fails: insufficient funds
        beneficiary(anisha, priyaSav, "Priya Nair", 0);
        transfer(anisha, anishaSav, priyaSav, "60000.00", "Furniture", 0);                // new beneficiary + large amount
        transfer(anisha, anishaSav, anishaCur, "225000.00", "Move to current", 0);         // above amount threshold
        for (int i = 0; i < 7; i++) transfer(priya, priyaSav, anishaSav, "450.00", "Split " + (i + 1), 0); // velocity burst

        jdbc.sql("INSERT INTO refund_requests (transaction_id, requested_by, reason) VALUES (:t, :c, :r)")
                .param("t", disputed).param("c", biswanath.id()).param("r", "Laptop order was cancelled by the seller").update();

        applyBackdating();
        log.info("seeded demo data: 5 people, 4 accounts, {} dated operations", backdate.size());
    }

    /** Printed to the console, not the logger: the PII masker would (correctly) hide the e-mails. */
    private void printCredentials() {
        System.out.printf("""

                ┌─ FinCore local demo logins (password for all: {}) ─────────────
                │  Customer  anisha@fincore.local     (Anisha Saha: banking, transfers, investments)
                │  Customer  biswanath@fincore.local  (Biswanath Saha: has a pending refund request)
                │  Admin     admin@fincore.local      (Manasi Saha: operations, fraud review, reconciliation)
                │  Auditor   auditor@fincore.local    (Sattwik Sarkar: read-only console and audit log)
                └────────────────────────────────────────────────────────────────
                %n""".replace("{}", "%s"), DEMO_PASSWORD);
    }

    private Actor person(String email, String name, String role, String hash) {
        return new Actor(customers.insert(email, hash, name, role), role);
    }

    private long open(Actor owner, String kind) {
        return accounts.insert(owner.id(), kind, "INR").id();
    }

    private Instant at(int daysAgo) {
        LocalDate d = LocalDate.now(zone).minusDays(daysAgo);
        ZonedDateTime t = d.atTime(9 + (seq * 7) % 10, (seq * 13) % 60).atZone(zone);
        seq++;
        return t.toInstant().isAfter(Instant.now()) ? Instant.now() : t.toInstant();
    }

    private String key() { return "seed-" + UUID.randomUUID(); }

    private UUID idOf(String body) {
        Object id = json.read(body, Map.class).get("id");
        return id == null ? null : UUID.fromString(id.toString());
    }

    private void deposit(Actor admin, long account, String amount, String ref, int daysAgo) {
        var o = payments.deposit(admin, key(), account, new BigDecimal(amount), ref);
        backdate.add(new Object[] { idOf(o.body()), at(daysAgo) });
    }

    private UUID transfer(Actor who, long from, long to, String amount, String ref, int daysAgo) {
        var o = payments.transfer(who, key(), new PaymentService.TransferCommand(from, to, new BigDecimal(amount), ref));
        UUID id = o.status() == 201 ? idOf(o.body()) : UUID.fromString(json.read(o.body(), Map.class).get("transactionId").toString());
        if (daysAgo > 0) backdate.add(new Object[] { id, at(daysAgo) });
        return id;
    }

    private void trade(Actor who, long account, String symbol, String side, int qty, int daysAgo) {
        BigDecimal close = jdbc.sql("""
                SELECT price FROM price_ticks WHERE symbol = :s AND at <= :t ORDER BY at DESC LIMIT 1
                """).param("s", symbol).param("t", Timestamp.from(at(daysAgo))).query(BigDecimal.class).single();
        var o = trades.placeAt(who, key(), new TradeService.OrderCommand(account, symbol, side, qty), close);
        Object txn = json.read(o.body(), Map.class).get("transactionId");
        if (txn != null) backdate.add(new Object[] { UUID.fromString(txn.toString()), at(daysAgo) });
    }

    private void beneficiary(Actor who, long account, String nickname, int daysAgo) {
        jdbc.sql("INSERT INTO beneficiaries (customer_id, account_id, nickname, created_at) VALUES (:c, :a, :n, :t)")
                .param("c", who.id()).param("a", account).param("n", nickname)
                .param("t", Timestamp.from(daysAgo == 0 ? Instant.now() : at(daysAgo))).update();
    }

    /**
     * Moves seeded rows to their story dates. Ledger and audit rows are append-only by trigger,
     * so this runs with session_replication_role = replica, which the local superuser may set.
     * This path exists only in the local profile.
     */
    private void applyBackdating() {
        tx.executeWithoutResult(s -> {
            jdbc.sql("SET LOCAL session_replication_role = replica").update();
            for (Object[] b : backdate) {
                UUID id = (UUID) b[0];
                Timestamp t = Timestamp.from((Instant) b[1]);
                jdbc.sql("UPDATE transactions SET created_at = :t, updated_at = :t WHERE id = :id").param("t", t).param("id", id).update();
                jdbc.sql("UPDATE ledger_entries SET created_at = :t WHERE transaction_id = :id").param("t", t).param("id", id).update();
                jdbc.sql("UPDATE transaction_status_history SET at = :t WHERE transaction_id = :id").param("t", t).param("id", id).update();
                jdbc.sql("UPDATE orders SET created_at = :t WHERE transaction_id = :id").param("t", t).param("id", id).update();
                jdbc.sql("""
                        UPDATE outbox_events SET created_at = :t, payload = jsonb_set(payload, '{at}', to_jsonb(CAST(:iso AS text)))
                        WHERE payload->>'transactionId' = :sid
                        """).param("t", t).param("iso", ((Instant) b[1]).atOffset(java.time.ZoneOffset.UTC).toString())
                        .param("sid", id.toString()).update();
                jdbc.sql("UPDATE audit_logs SET created_at = :t WHERE entity_id = :sid OR after_state->'order'->>'transactionId' = :sid")
                        .param("t", t).param("sid", id.toString()).update();
            }
        });
    }
}
