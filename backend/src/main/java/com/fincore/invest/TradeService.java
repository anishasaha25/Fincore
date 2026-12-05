package com.fincore.invest;

import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.common.Json;
import com.fincore.common.Outbox;
import com.fincore.common.ProblemHandler;
import com.fincore.identity.TokenService;
import com.fincore.invest.PortfolioMath.Position;
import com.fincore.payments.IdempotencyStore;
import com.fincore.payments.PaymentService;
import com.fincore.payments.PaymentService.Outcome;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Market orders, filled at the current simulated price. One transaction covers the order row,
 * the holding update and the cash leg in the ledger, so a buy can never leave shares without
 * the matching debit. Lock order: idempotency key, holding row, then accounts in id order.
 */
@Service
public class TradeService {
    public record OrderCommand(long accountId, String symbol, String side, int quantity) {}
    public record OrderView(UUID id, String symbol, String side, BigDecimal quantity, BigDecimal fillPrice, BigDecimal amount,
                            String status, String rejectCode, BigDecimal realizedPnl, UUID transactionId, long accountId,
                            OffsetDateTime createdAt) {}

    private final JdbcClient jdbc;
    private final IdempotencyStore idempotency;
    private final PaymentService payments;
    private final MarketService market;
    private final AuditLog audit;
    private final Outbox outbox;
    private final Json json;

    public TradeService(JdbcClient jdbc, IdempotencyStore idempotency, PaymentService payments, MarketService market,
                        AuditLog audit, Outbox outbox, Json json) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.payments = payments;
        this.market = market;
        this.audit = audit;
        this.outbox = outbox;
        this.json = json;
    }

    @Transactional
    public Outcome place(Actor actor, String idemKey, OrderCommand cmd) {
        return placeAt(actor, idemKey, cmd, null);
    }

    /** {@code price == null} fills at the live price; the local demo seeder passes historical closes. */
    @Transactional
    public Outcome placeAt(Actor actor, String idemKey, OrderCommand cmd, BigDecimal fixedPrice) {
        String side = cmd.side() == null ? "" : cmd.side().toUpperCase();
        if (!side.equals("BUY") && !side.equals("SELL")) throw ApiException.badRequest("invalid-side", "side must be BUY or SELL");
        if (cmd.quantity() < 1 || cmd.quantity() > 100_000) throw ApiException.badRequest("invalid-quantity", "Quantity must be a whole number from 1 to 100,000");
        String symbol = cmd.symbol().toUpperCase();

        String hash = TokenService.sha256("order|" + cmd.accountId() + "|" + symbol + "|" + side + "|" + cmd.quantity());
        Optional<IdempotencyStore.Stored> prior = idempotency.claim(actor.id(), idemKey, hash);
        if (prior.isPresent()) return new Outcome(prior.get().status(), prior.get().body(), true);

        BigDecimal price = fixedPrice != null ? fixedPrice : market.lastPrice(symbol);
        BigDecimal qty = BigDecimal.valueOf(cmd.quantity());
        BigDecimal amount = qty.multiply(price).setScale(2, RoundingMode.HALF_EVEN);
        boolean buy = side.equals("BUY");

        jdbc.sql("INSERT INTO holdings (customer_id, symbol, quantity, avg_cost) VALUES (:c, :s, 0, 0) ON CONFLICT DO NOTHING")
                .param("c", actor.id()).param("s", symbol).update();
        Position pos = jdbc.sql("SELECT quantity, avg_cost, realized_pnl AS realized FROM holdings WHERE customer_id = :c AND symbol = :s FOR NO KEY UPDATE")
                .param("c", actor.id()).param("s", symbol).query(Position.class).single();

        UUID orderId = UUID.randomUUID();
        if (!buy && qty.compareTo(pos.quantity()) > 0) {
            return reject(actor, idemKey, orderId, cmd, symbol, side, qty, price, "INSUFFICIENT_QUANTITY",
                    "You hold " + pos.quantity().stripTrailingZeros().toPlainString() + " " + symbol + " shares");
        }
        String memo = side + " " + cmd.quantity() + " " + symbol + " @ " + price.toPlainString();
        PaymentService.Settlement s = payments.settleTrade(actor, cmd.accountId(), amount, buy, memo);
        if (!s.ok()) {
            return reject(actor, idemKey, orderId, cmd, symbol, side, qty, price, s.failureCode(),
                    "INSUFFICIENT_FUNDS".equals(s.failureCode()) ? "Not enough cash in the selected account" : "The account cannot trade right now");
        }

        BigDecimal realized = buy ? null : PortfolioMath.realizedOn(pos, qty, price);
        Position next = buy ? PortfolioMath.buy(pos, qty, price) : PortfolioMath.sell(pos, qty, price);
        jdbc.sql("UPDATE holdings SET quantity = :q, avg_cost = :a, realized_pnl = :r, updated_at = now() WHERE customer_id = :c AND symbol = :s")
                .param("q", next.quantity()).param("a", next.avgCost()).param("r", next.realized())
                .param("c", actor.id()).param("s", symbol).update();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, account_id, symbol, side, quantity, fill_price, amount, status, transaction_id, realized_pnl)
                VALUES (:id, :c, :a, :s, :side, :q, :p, :amt, 'FILLED', :t, :r)
                """)
                .param("id", orderId).param("c", actor.id()).param("a", cmd.accountId()).param("s", symbol).param("side", side)
                .param("q", qty).param("p", price).param("amt", amount).param("t", s.transactionId()).param("r", realized).update();

        OrderView view = get(orderId);
        outbox.append("account", Long.toString(cmd.accountId()), "order.filled", Map.of("orderId", orderId, "symbol", symbol, "side", side, "quantity", cmd.quantity(), "amount", amount.toPlainString()));
        audit.record(actor, "ORDER.FILLED", "order", orderId.toString(), Map.of("quantity", pos.quantity(), "avgCost", pos.avgCost()),
                Map.of("quantity", next.quantity(), "avgCost", next.avgCost(), "order", view));
        String body = json.write(view);
        idempotency.complete(actor.id(), idemKey, s.transactionId(), 201, body);
        return new Outcome(201, body, false);
    }

    private Outcome reject(Actor actor, String idemKey, UUID orderId, OrderCommand cmd, String symbol, String side,
                           BigDecimal qty, BigDecimal price, String code, String message) {
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, account_id, symbol, side, quantity, fill_price, status, reject_code)
                VALUES (:id, :c, :a, :s, :side, :q, :p, 'REJECTED', :code)
                """)
                .param("id", orderId).param("c", actor.id()).param("a", cmd.accountId()).param("s", symbol).param("side", side)
                .param("q", qty).param("p", price).param("code", code).update();
        audit.record(actor, "ORDER.REJECTED", "order", orderId.toString(), null, Map.of("code", code, "symbol", symbol, "side", side));
        ProblemDetail pd = ProblemHandler.problem(HttpStatus.UNPROCESSABLE_ENTITY, "order-rejected", message);
        pd.setProperty("orderId", orderId);
        pd.setProperty("rejectCode", code);
        String body = json.write(pd);
        idempotency.complete(actor.id(), idemKey, null, 422, body);
        return new Outcome(422, body, false);
    }

    private static final String ORDER_COLS = """
            id, symbol, side, quantity, fill_price, amount, status, reject_code, realized_pnl, transaction_id, account_id, created_at""";

    public OrderView get(UUID id) {
        return jdbc.sql("SELECT " + ORDER_COLS + " FROM orders WHERE id = :id").param("id", id).query(OrderView.class).single();
    }

    public List<OrderView> recent(Actor actor, int limit) {
        return jdbc.sql("SELECT " + ORDER_COLS + " FROM orders WHERE customer_id = :c ORDER BY created_at DESC LIMIT :n")
                .param("c", actor.id()).param("n", limit).query(OrderView.class).list();
    }
}
