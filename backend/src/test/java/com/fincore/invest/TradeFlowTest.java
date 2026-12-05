package com.fincore.invest;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.Concurrently;
import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.invest.TradeService.OrderCommand;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class TradeFlowTest extends PostgresIntegrationTest {
    @Autowired TradeService trades;
    @Autowired PortfolioService portfolio;
    @Autowired TestData data;
    @Autowired JdbcClient jdbc;

    private int order(Actor a, long acct, String side, int qty, String price) {
        return trades.placeAt(a, "o-" + UUID.randomUUID(), new OrderCommand(acct, "INFY", side, qty), new BigDecimal(price)).status();
    }

    @Test
    @DisplayName("Buy then sell: cash moves through the ledger, holdings and realized P&L are exact")
    void buyThenSell() {
        Actor a = data.customer("CUSTOMER");
        long acct = data.fundedAccount(a, "10000.00");
        assertThat(order(a, acct, "BUY", 10, "500.00")).isEqualTo(201);   // −5,000
        assertThat(order(a, acct, "BUY", 10, "600.00")).isEqualTo(422);   // needs 6,000, only 5,000 left
        assertThat(data.balance(acct)).isEqualByComparingTo("5000.00");
        // second buy was rejected: insufficient funds, committed as FAILED transaction + REJECTED order
        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE customer_id = :c AND status = 'REJECTED' AND reject_code = 'INSUFFICIENT_FUNDS'")
                .param("c", a.id()).query(Long.class).single()).isEqualTo(1);

        assertThat(order(a, acct, "SELL", 4, "550.00")).isEqualTo(201);  // +2,200, realized 4 × 50 = 200
        assertThat(data.balance(acct)).isEqualByComparingTo("7200.00");
        assertThat(data.balance(acct)).isEqualByComparingTo(data.ledgerBalance(acct));
        var h = portfolio.portfolio(a).holdings().get(0);
        assertThat(h.quantity()).isEqualByComparingTo("6");
        assertThat(h.avgCost()).isEqualByComparingTo("500.00");
        assertThat(h.realized()).isEqualByComparingTo("200.00");
    }

    @Test
    @DisplayName("Ten concurrent sells of 2 from a 10-share holding: exactly five fill, no oversell")
    void noOversellUnderConcurrency() throws Exception {
        Actor a = data.customer("CUSTOMER");
        long acct = data.fundedAccount(a, "10000.00");
        order(a, acct, "BUY", 10, "100.00");
        List<Integer> out = Concurrently.run(10, i -> () -> order(a, acct, "SELL", 2, "110.00"));
        assertThat(out.stream().filter(s -> s == 201)).hasSize(5);
        assertThat(out.stream().filter(s -> s == 422)).hasSize(5);
        assertThat(jdbc.sql("SELECT quantity FROM holdings WHERE customer_id = :c AND symbol = 'INFY'").param("c", a.id())
                .query(BigDecimal.class).single()).isEqualByComparingTo("0");
        assertThat(data.balance(acct)).isEqualByComparingTo("10100.00");
    }

    @Test
    @DisplayName("Retried order with the same key fills once")
    void idempotentOrder() {
        Actor a = data.customer("CUSTOMER");
        long acct = data.fundedAccount(a, "10000.00");
        var cmd = new OrderCommand(acct, "INFY", "BUY", 3);
        var first = trades.placeAt(a, "same-order-key", cmd, new BigDecimal("100.00"));
        var again = trades.placeAt(a, "same-order-key", cmd, new BigDecimal("100.00"));
        assertThat(again.replayed()).isTrue();
        assertThat(again.body()).isEqualTo(first.body());
        assertThat(data.balance(acct)).isEqualByComparingTo("9700.00");
    }

    @Test
    @DisplayName("Performance history replays filled orders against daily closes")
    void performanceSeries() {
        Actor a = data.customer("CUSTOMER");
        long acct = data.fundedAccount(a, "100000.00");
        order(a, acct, "BUY", 10, "1500.00");
        var points = portfolio.performance(a, 30, java.time.ZoneId.of("Asia/Kolkata"));
        assertThat(points).isNotEmpty();
        var last = points.get(points.size() - 1);
        BigDecimal close = jdbc.sql("SELECT price FROM price_ticks WHERE symbol = 'INFY' ORDER BY at DESC LIMIT 1").query(BigDecimal.class).single();
        assertThat(last.invested()).isEqualByComparingTo("15000.00");
        assertThat(last.value()).isEqualByComparingTo(close.multiply(BigDecimal.TEN));
    }
}
