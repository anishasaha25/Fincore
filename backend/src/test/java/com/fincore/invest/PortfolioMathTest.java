package com.fincore.invest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fincore.common.ApiException;
import com.fincore.invest.PortfolioMath.Position;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Every expected value below was calculated by hand; the working is in the comments. */
class PortfolioMathTest {
    static BigDecimal d(String s) { return new BigDecimal(s); }

    @Test
    @DisplayName("Two buys average the cost by quantity")
    void weightedAverage() {
        // 10 @ 100 then 30 @ 120  →  (1000 + 3600) / 40 = 115
        Position p = PortfolioMath.buy(PortfolioMath.buy(Position.EMPTY, d("10"), d("100")), d("30"), d("120"));
        assertThat(p.quantity()).isEqualByComparingTo("40");
        assertThat(p.avgCost()).isEqualByComparingTo("115");
        assertThat(p.costBasis()).isEqualByComparingTo("4600.00");
    }

    @Test
    @DisplayName("A sell realizes against average cost and leaves the average unchanged")
    void partialSell() {
        // hold 40 @ 115, sell 15 @ 130  →  realized = 15 × (130 − 115) = 225; 25 left @ 115
        Position p = new Position(d("40"), d("115"), BigDecimal.ZERO);
        Position after = PortfolioMath.sell(p, d("15"), d("130"));
        assertThat(after.realized()).isEqualByComparingTo("225");
        assertThat(after.quantity()).isEqualByComparingTo("25");
        assertThat(after.avgCost()).isEqualByComparingTo("115");
    }

    @Test
    @DisplayName("Selling at a loss gives negative realized P&L")
    void lossSale() {
        // hold 20 @ 1512.40, sell 20 @ 1460.15  →  20 × (−52.25) = −1045.00
        Position after = PortfolioMath.sell(new Position(d("20"), d("1512.40"), BigDecimal.ZERO), d("20"), d("1460.15"));
        assertThat(after.realized()).isEqualByComparingTo("-1045.00");
        assertThat(after.quantity()).isZero();
        assertThat(after.avgCost()).as("average resets when flat").isZero();
    }

    @Test
    @DisplayName("Sell everything, then buy again: the new average ignores the old lot")
    void flatThenRebuy() {
        Position p = PortfolioMath.buy(Position.EMPTY, d("10"), d("50"));
        p = PortfolioMath.sell(p, d("10"), d("60"));               // realized 100
        p = PortfolioMath.buy(p, d("4"), d("75"));                  // fresh lot: avg 75
        assertThat(p.avgCost()).isEqualByComparingTo("75");
        assertThat(p.realized()).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("Unrealized P&L, market value and return on cost")
    void unrealized() {
        // 25 @ 115, last 121.80  →  value 3045.00, cost 2875.00, unrealized 170.00, return 5.91%
        Position p = new Position(d("25"), d("115"), BigDecimal.ZERO);
        assertThat(PortfolioMath.marketValue(p, d("121.80"))).isEqualByComparingTo("3045.00");
        assertThat(PortfolioMath.unrealized(p, d("121.80"))).isEqualByComparingTo("170.00");
        assertThat(PortfolioMath.returnPct(d("170.00"), p.costBasis())).isEqualByComparingTo("5.91");
    }

    @Test
    @DisplayName("Repeating average rounds half-even at 6 decimals")
    void roundingOfAverage() {
        // 3 @ 10 then 3 @ 10.01 ... use 1 @ 10, 2 @ 11  →  32/3 = 10.666666..7
        Position p = PortfolioMath.buy(PortfolioMath.buy(Position.EMPTY, d("1"), d("10")), d("2"), d("11"));
        assertThat(p.avgCost()).isEqualByComparingTo("10.666667");
    }

    @Test
    @DisplayName("Cannot sell more than held")
    void noShortSelling() {
        assertThatThrownBy(() -> PortfolioMath.sell(new Position(d("5"), d("10"), BigDecimal.ZERO), d("6"), d("10")))
                .isInstanceOf(ApiException.class);
    }
}
