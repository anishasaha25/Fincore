package com.fincore.invest;

import com.fincore.common.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Weighted-average cost accounting, with exact decimal arithmetic.
 * <ul>
 *   <li>Buy: {@code avg' = (q·avg + qb·pb) / (q + qb)}; realized unchanged.</li>
 *   <li>Sell: {@code realized' = realized + qs·(ps − avg)}; avg unchanged; avg resets to 0 when flat.</li>
 *   <li>Unrealized: {@code q·(last − avg)}.</li>
 * </ul>
 * Average cost keeps 6 decimals (the column scale); money results are rounded half-even to paise.
 */
public final class PortfolioMath {
    public record Position(BigDecimal quantity, BigDecimal avgCost, BigDecimal realized) {
        public static final Position EMPTY = new Position(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

        public BigDecimal costBasis() { return quantity.multiply(avgCost).setScale(2, RoundingMode.HALF_EVEN); }
    }

    private PortfolioMath() {}

    public static Position buy(Position p, BigDecimal qty, BigDecimal price) {
        requirePositive(qty, price);
        BigDecimal newQty = p.quantity().add(qty);
        BigDecimal avg = p.quantity().multiply(p.avgCost()).add(qty.multiply(price))
                .divide(newQty, 6, RoundingMode.HALF_EVEN);
        return new Position(newQty, avg, p.realized());
    }

    public static Position sell(Position p, BigDecimal qty, BigDecimal price) {
        requirePositive(qty, price);
        if (qty.compareTo(p.quantity()) > 0) {
            throw ApiException.unprocessable("insufficient-quantity", "You hold " + p.quantity().stripTrailingZeros().toPlainString() + " shares");
        }
        BigDecimal gain = qty.multiply(price.subtract(p.avgCost()));
        BigDecimal left = p.quantity().subtract(qty);
        return new Position(left, left.signum() == 0 ? BigDecimal.ZERO : p.avgCost(),
                p.realized().add(gain).setScale(4, RoundingMode.HALF_EVEN));
    }

    /** Realized gain of selling {@code qty} at {@code price} from position {@code p}. */
    public static BigDecimal realizedOn(Position p, BigDecimal qty, BigDecimal price) {
        return qty.multiply(price.subtract(p.avgCost())).setScale(2, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal unrealized(Position p, BigDecimal last) {
        return p.quantity().multiply(last.subtract(p.avgCost())).setScale(2, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal marketValue(Position p, BigDecimal last) {
        return p.quantity().multiply(last).setScale(2, RoundingMode.HALF_EVEN);
    }

    /** Return on cost in percent, 2 decimals; zero when there is no cost basis. */
    public static BigDecimal returnPct(BigDecimal gain, BigDecimal cost) {
        return cost.signum() == 0 ? BigDecimal.ZERO : gain.multiply(BigDecimal.valueOf(100)).divide(cost, 2, RoundingMode.HALF_EVEN);
    }

    private static void requirePositive(BigDecimal qty, BigDecimal price) {
        if (qty.signum() <= 0 || price.signum() <= 0) throw new IllegalArgumentException("quantity and price must be positive");
    }
}
