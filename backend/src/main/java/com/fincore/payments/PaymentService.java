package com.fincore.payments;

import com.fincore.banking.AccountRepository;
import com.fincore.banking.AccountRepository.Account;
import com.fincore.banking.AccountService;
import com.fincore.banking.BankingProperties;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.common.Json;
import com.fincore.common.Money;
import com.fincore.common.Outbox;
import com.fincore.common.ProblemHandler;
import com.fincore.identity.TokenService;
import com.fincore.payments.TransactionRepository.Txn;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Money movement. Every public method is one database transaction that:
 * <ol>
 *   <li>claims the idempotency key (or returns the stored outcome),</li>
 *   <li>locks every affected account in ascending id order,</li>
 *   <li>checks funds and limits <em>after</em> the lock,</li>
 *   <li>writes a balanced DEBIT/CREDIT pair, updates cached balances, appends an outbox event
 *       and an audit row, then commits.</li>
 * </ol>
 * Business rejections (insufficient funds, limit exceeded) are committed as FAILED transactions
 * so they are visible, auditable and replay the same response on retry.
 */
@Service
public class PaymentService {
    public record TransferCommand(long fromAccountId, long toAccountId, BigDecimal amount, String reference) {}

    /** HTTP status and JSON body, exactly as first returned; replayed verbatim on retries. */
    public record Outcome(int status, String body, boolean replayed) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();

    private final TransactionRepository txns;
    private final AccountRepository accounts;
    private final AccountService accountService;
    private final IdempotencyStore idempotency;
    private final Outbox outbox;
    private final AuditLog audit;
    private final Json json;
    private final BankingProperties props;
    private final JdbcClient jdbc;

    public PaymentService(TransactionRepository txns, AccountRepository accounts, AccountService accountService,
                          IdempotencyStore idempotency, Outbox outbox, AuditLog audit, Json json,
                          BankingProperties props, JdbcClient jdbc) {
        this.txns = txns;
        this.accounts = accounts;
        this.accountService = accountService;
        this.idempotency = idempotency;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
        this.props = props;
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ transfer

    @Transactional
    public Outcome transfer(Actor actor, String idemKey, TransferCommand cmd) {
        BigDecimal amount = Money.requirePositive(cmd.amount());
        String reference = cmd.reference() == null ? null : cmd.reference().strip();
        String hash = TokenService.sha256("transfer|" + cmd.fromAccountId() + "|" + cmd.toAccountId() + "|"
                + amount.toPlainString() + "|" + (reference == null ? "" : reference));

        Optional<IdempotencyStore.Stored> prior = idempotency.claim(actor.id(), idemKey, hash);
        if (prior.isPresent()) {
            return new Outcome(prior.get().status(), prior.get().body(), true);
        }
        requireActive(actor);

        // Authorization and existence checks throw (and roll back, releasing the key):
        // these are not payments, they are invalid requests.
        if (cmd.fromAccountId() == cmd.toAccountId()) {
            throw ApiException.unprocessable("same-account", "Source and destination must differ");
        }
        Account from = accounts.find(cmd.fromAccountId())
                .filter(a -> a.customerId() == actor.id() && !a.isSystem())
                .orElseThrow(() -> ApiException.notFound("Source account"));
        Account to = accounts.find(cmd.toAccountId()).filter(a -> !a.isSystem())
                .orElseThrow(() -> ApiException.notFound("Destination account"));
        if (to.customerId() != actor.id() && !isBeneficiary(actor.id(), to.id())) {
            throw ApiException.unprocessable("not-a-beneficiary", "Destination must be your own account or a registered beneficiary");
        }

        UUID id = UUID.randomUUID();
        txns.insert(id, newRef(), "TRANSFER", actor.id(), from.id(), to.id(), amount, from.currency(), reference, null);

        // ---- validation (no locks yet: static rules only)
        String failure = null;
        if (!from.isActive() || !to.isActive()) failure = "ACCOUNT_NOT_ACTIVE";
        else if (!from.currency().equals(to.currency())) failure = "CURRENCY_MISMATCH";
        else if (amount.compareTo(accountService.limits(from.id()).perTxnLimit()) > 0) failure = "PER_TRANSACTION_LIMIT";
        if (failure != null) {
            return fail(actor, idemKey, id, PaymentStatus.INITIATED, failure);
        }
        txns.transition(id, PaymentStatus.INITIATED, PaymentStatus.VALIDATED, null, null);

        // ---- processing: lock, then re-check everything that depends on balances or history
        List<Account> locked = accounts.lockInOrder(List.of(from.id(), to.id()));
        txns.transition(id, PaymentStatus.VALIDATED, PaymentStatus.PROCESSING, null, "locked " + locked.size() + " accounts");
        Account src = pick(locked, from.id());
        Account dst = pick(locked, to.id());

        if (!src.isActive() || !dst.isActive()) {
            return fail(actor, idemKey, id, PaymentStatus.PROCESSING, "ACCOUNT_NOT_ACTIVE");
        }
        // Serialised per source account by the row lock above, so two transfers cannot both
        // squeeze under the daily limit.
        BigDecimal usedToday = txns.outgoingSince(src.id(), startOfBusinessDay());
        if (usedToday.add(amount).compareTo(accountService.limits(src.id()).dailyLimit()) > 0) {
            return fail(actor, idemKey, id, PaymentStatus.PROCESSING, "DAILY_LIMIT_EXCEEDED");
        }
        if (src.balance().compareTo(amount) < 0) {
            return fail(actor, idemKey, id, PaymentStatus.PROCESSING, "INSUFFICIENT_FUNDS");
        }

        post(id, src, dst, amount);
        txns.transition(id, PaymentStatus.PROCESSING, PaymentStatus.SUCCESS, null, null);
        Txn done = txns.find(id).orElseThrow();
        outbox.append("account", Long.toString(src.id()), "payment.succeeded", event(done));
        audit.record(actor, "PAYMENT.TRANSFER", "transaction", id.toString(), null, view(done));

        String body = json.write(view(done));
        idempotency.complete(actor.id(), idemKey, id, HttpStatus.CREATED.value(), body);
        return new Outcome(HttpStatus.CREATED.value(), body, false);
    }

    // ------------------------------------------------------------------ deposit (admin)

    /** Cash-in from the SYSTEM clearing account, so deposits are double-entry too. */
    @Transactional
    public Outcome deposit(Actor admin, String idemKey, long accountId, BigDecimal rawAmount, String reference) {
        BigDecimal amount = Money.requirePositive(rawAmount);
        String hash = TokenService.sha256("deposit|" + accountId + "|" + amount.toPlainString() + "|" + (reference == null ? "" : reference));
        Optional<IdempotencyStore.Stored> prior = idempotency.claim(admin.id(), idemKey, hash);
        if (prior.isPresent()) return new Outcome(prior.get().status(), prior.get().body(), true);

        Account target = accounts.find(accountId).filter(a -> !a.isSystem()).orElseThrow(() -> ApiException.notFound("Account"));
        long cash = accounts.systemCashAccountId(target.currency());

        UUID id = UUID.randomUUID();
        txns.insert(id, newRef(), "DEPOSIT", admin.id(), cash, target.id(), amount, target.currency(), reference, null);
        txns.transition(id, PaymentStatus.INITIATED, PaymentStatus.VALIDATED, null, null);
        List<Account> locked = accounts.lockInOrder(List.of(cash, target.id()));
        txns.transition(id, PaymentStatus.VALIDATED, PaymentStatus.PROCESSING, null, null);
        Account dst = pick(locked, target.id());
        if (!dst.isActive()) return fail(admin, idemKey, id, PaymentStatus.PROCESSING, "ACCOUNT_NOT_ACTIVE");

        post(id, pick(locked, cash), dst, amount);
        txns.transition(id, PaymentStatus.PROCESSING, PaymentStatus.SUCCESS, null, null);
        Txn done = txns.find(id).orElseThrow();
        outbox.append("account", Long.toString(dst.id()), "payment.succeeded", event(done));
        audit.record(admin, "PAYMENT.DEPOSIT", "transaction", id.toString(), null, view(done));
        String body = json.write(view(done));
        idempotency.complete(admin.id(), idemKey, id, HttpStatus.CREATED.value(), body);
        return new Outcome(HttpStatus.CREATED.value(), body, false);
    }

    // ------------------------------------------------------------------ reversal (admin)

    /**
     * Reverses a settled payment with compensating entries. The original ledger rows are
     * never touched. Locks: original transaction row first, then accounts in id order.
     */
    @Transactional
    public TransferView reverse(Actor admin, UUID originalId, String reason) {
        Txn original = txns.lock(originalId).orElseThrow(() -> ApiException.notFound("Transaction"));
        if (original.status() == PaymentStatus.REVERSED) {
            throw ApiException.conflict("already-reversed", "Transaction has already been reversed");
        }
        if (original.status() != PaymentStatus.SUCCESS || "REVERSAL".equals(original.kind())) {
            throw ApiException.conflict("not-reversible", "Only settled transfers and deposits can be reversed");
        }
        TransferView before = view(original);

        List<Account> locked = accounts.lockInOrder(List.of(original.sourceAccountId(), original.destAccountId()));
        Account payee = pick(locked, original.destAccountId());   // money comes back from here
        Account payer = pick(locked, original.sourceAccountId());
        if (!payee.isSystem() && payee.balance().compareTo(original.amount()) < 0) {
            throw ApiException.conflict("insufficient-funds-for-reversal",
                    "Destination account no longer holds enough funds to reverse this payment");
        }

        UUID revId = UUID.randomUUID();
        txns.insert(revId, newRef(), "REVERSAL", admin.id(), payee.id(), payer.id(), original.amount(),
                original.currency(), "Reversal of " + original.publicRef() + ": " + reason, original.id());
        txns.transition(revId, PaymentStatus.INITIATED, PaymentStatus.VALIDATED, null, null);
        txns.transition(revId, PaymentStatus.VALIDATED, PaymentStatus.PROCESSING, null, null);
        post(revId, payee, payer, original.amount());
        txns.transition(revId, PaymentStatus.PROCESSING, PaymentStatus.SUCCESS, null, null);
        txns.transition(original.id(), PaymentStatus.SUCCESS, PaymentStatus.REVERSED, null, "reversed by " + revId);

        Txn after = txns.find(original.id()).orElseThrow();
        outbox.append("account", Long.toString(payer.id()), "payment.reversed",
                Map.of("transactionId", original.id(), "reversalId", revId, "amount", original.amount().toPlainString()));
        audit.record(admin, "PAYMENT.REVERSE", "transaction", original.id().toString(), before,
                Map.of("transaction", view(after), "reversalId", revId, "reason", reason));
        return view(txns.find(revId).orElseThrow());
    }

    // ------------------------------------------------------------------ trade settlement

    public record Settlement(UUID transactionId, String failureCode) {
        public boolean ok() { return failureCode == null; }
    }

    /**
     * Cash leg of a buy or sell, inside the caller's transaction (the order and holding update
     * commit with it). Same lock order and ledger posting as a transfer; the counterparty is
     * the SYSTEM brokerage account. A rejected buy is committed as a FAILED transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Settlement settleTrade(Actor actor, long accountId, BigDecimal amount, boolean buy, String reference) {
        requireActive(actor);
        Account acct = accounts.find(accountId)
                .filter(a -> a.customerId() == actor.id() && !a.isSystem())
                .orElseThrow(() -> ApiException.notFound("Account"));
        long broker = accounts.systemAccountId("SYS-BROKER-INR");
        long src = buy ? acct.id() : broker, dst = buy ? broker : acct.id();

        UUID id = UUID.randomUUID();
        txns.insert(id, newRef(), "TRADE", actor.id(), src, dst, amount, acct.currency(), reference, null);
        txns.transition(id, PaymentStatus.INITIATED, PaymentStatus.VALIDATED, null, null);
        List<Account> locked = accounts.lockInOrder(List.of(src, dst));
        txns.transition(id, PaymentStatus.VALIDATED, PaymentStatus.PROCESSING, null, null);
        Account from = pick(locked, src), to = pick(locked, dst);

        String failure = null;
        if (!pick(locked, acct.id()).isActive()) failure = "ACCOUNT_NOT_ACTIVE";
        else if (buy && from.balance().compareTo(amount) < 0) failure = "INSUFFICIENT_FUNDS";
        if (failure != null) {
            txns.transition(id, PaymentStatus.PROCESSING, PaymentStatus.FAILED, failure, null);
            return new Settlement(id, failure);
        }
        post(id, from, to, amount);
        txns.transition(id, PaymentStatus.PROCESSING, PaymentStatus.SUCCESS, null, null);
        Txn done = txns.find(id).orElseThrow();
        outbox.append("account", Long.toString(acct.id()), "payment.succeeded", event(done));
        return new Settlement(id, null);
    }

    private void requireActive(Actor actor) {
        String status = jdbc.sql("SELECT status FROM customers WHERE id = :id").param("id", actor.id()).query(String.class).single();
        if (!"ACTIVE".equals(status)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "customer-suspended", "This profile is suspended. Contact support to restore access.");
        }
    }

    // ------------------------------------------------------------------ reads

    public TransferView get(Actor actor, UUID id) {
        Txn t = txns.find(id).orElseThrow(() -> ApiException.notFound("Transaction"));
        boolean staff = actor.isAdmin() || "AUDITOR".equals(actor.role());
        if (!staff && !ownsEither(actor.id(), t)) throw ApiException.notFound("Transaction");
        return view(t).withHistory(txns.history(id));
    }

    public List<TransferView> recent(Actor actor, int limit) {
        return txns.recentVisibleTo(actor.id(), limit).stream().map(PaymentService::view).toList();
    }

    // ------------------------------------------------------------------ internals

    private void post(UUID txnId, Account from, Account to, BigDecimal amount) {
        BigDecimal fromAfter = accounts.applyDelta(from.id(), amount.negate());
        BigDecimal toAfter = accounts.applyDelta(to.id(), amount);
        txns.ledgerEntry(txnId, from.id(), "DEBIT", amount, fromAfter);
        txns.ledgerEntry(txnId, to.id(), "CREDIT", amount, toAfter);
    }

    private Outcome fail(Actor actor, String idemKey, UUID id, PaymentStatus from, String code) {
        txns.transition(id, from, PaymentStatus.FAILED, code, null);
        Txn t = txns.find(id).orElseThrow();
        outbox.append("account", Long.toString(t.sourceAccountId()), "payment.failed", event(t));
        audit.record(actor, "PAYMENT.FAILED", "transaction", id.toString(), null, view(t));

        ProblemDetail pd = ProblemHandler.problem(HttpStatus.UNPROCESSABLE_ENTITY, "payment-failed", describe(code));
        pd.setProperty("transactionId", id);
        pd.setProperty("failureCode", code);
        String body = json.write(pd);
        idempotency.complete(actor.id(), idemKey, id, HttpStatus.UNPROCESSABLE_ENTITY.value(), body);
        return new Outcome(HttpStatus.UNPROCESSABLE_ENTITY.value(), body, false);
    }

    private static String describe(String code) {
        return switch (code) {
            case "INSUFFICIENT_FUNDS" -> "Insufficient funds in the source account";
            case "DAILY_LIMIT_EXCEEDED" -> "Transfer would exceed the daily limit for this account";
            case "PER_TRANSACTION_LIMIT" -> "Amount exceeds the per-transaction limit for this account";
            case "CURRENCY_MISMATCH" -> "Accounts use different currencies";
            case "ACCOUNT_NOT_ACTIVE" -> "Source or destination account is not active";
            default -> "Payment failed";
        };
    }

    private boolean isBeneficiary(long customerId, long accountId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM beneficiaries WHERE customer_id = :c AND account_id = :a)")
                .param("c", customerId).param("a", accountId).query(Boolean.class).single();
    }

    private boolean ownsEither(long customerId, Txn t) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM accounts WHERE customer_id = :c AND id IN (:s, :d))")
                .param("c", customerId).param("s", t.sourceAccountId()).param("d", t.destAccountId())
                .query(Boolean.class).single();
    }

    private OffsetDateTime startOfBusinessDay() {
        return ZonedDateTime.now(props.businessZone()).toLocalDate().atStartOfDay(props.businessZone()).toOffsetDateTime();
    }

    private static Account pick(List<Account> locked, long id) {
        return locked.stream().filter(a -> a.id() == id).findFirst()
                .orElseThrow(() -> new IllegalStateException("account " + id + " was not locked"));
    }

    private static String newRef() {
        char[] c = new char[8];
        for (int i = 0; i < c.length; i++) c[i] = B32[RANDOM.nextInt(B32.length)];
        return "txn_" + new String(c);
    }

    private static Map<String, Object> event(Txn t) {
        return Map.of(
                "transactionId", t.id(), "ref", t.publicRef(), "kind", t.kind(), "status", t.status().name(),
                "sourceAccountId", t.sourceAccountId(), "destAccountId", t.destAccountId(),
                "amount", t.amount().toPlainString(), "currency", t.currency(),
                "failureCode", t.failureCode() == null ? "" : t.failureCode(), "at", t.updatedAt().toString());
    }

    static TransferView view(Txn t) {
        return new TransferView(t.id(), t.publicRef(), t.kind(), t.status().name(), t.failureCode(), t.sourceAccountId(),
                t.destAccountId(), Money.of(t.amount()), t.currency(), t.reference(), t.reversesId(), t.createdAt(), null, null, null);
    }

    public record TransferView(UUID id, String ref, String kind, String status, String failureCode, long fromAccountId,
                               long toAccountId, BigDecimal amount, String currency, String reference, UUID reverses,
                               OffsetDateTime createdAt, List<TransactionRepository.StatusChange> history,
                               String category, String categorySource) {
        TransferView withHistory(List<TransactionRepository.StatusChange> h) {
            return new TransferView(id, ref, kind, status, failureCode, fromAccountId, toAccountId, amount, currency,
                    reference, reverses, createdAt, h, category, categorySource);
        }
        public TransferView withCategory(String c, String source) {
            return new TransferView(id, ref, kind, status, failureCode, fromAccountId, toAccountId, amount, currency,
                    reference, reverses, createdAt, history, c, source);
        }
    }
}
