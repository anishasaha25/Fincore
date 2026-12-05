package com.fincore.invest;

import com.fincore.common.Actor;
import com.fincore.invest.MarketService.Close;
import com.fincore.invest.PortfolioMath.Position;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class PortfolioService {
    public record Holding(String symbol, String name, String sector, BigDecimal quantity, BigDecimal avgCost, BigDecimal lastPrice,
                          BigDecimal marketValue, BigDecimal costBasis, BigDecimal unrealized, BigDecimal unrealizedPct,
                          BigDecimal realized, BigDecimal dayChange, BigDecimal weightPct) {}
    public record Slice(String label, BigDecimal value, BigDecimal pct) {}
    public record Portfolio(BigDecimal marketValue, BigDecimal costBasis, BigDecimal unrealized, BigDecimal unrealizedPct,
                            BigDecimal realized, BigDecimal dayChange, List<Holding> holdings, List<Slice> bySector) {}
    public record Point(LocalDate date, BigDecimal value, BigDecimal invested) {}

    private final JdbcClient jdbc;
    private final MarketService market;

    public PortfolioService(JdbcClient jdbc, MarketService market) {
        this.jdbc = jdbc;
        this.market = market;
    }

    public Portfolio portfolio(Actor actor) {
        record Row(String symbol, String name, String sector, BigDecimal quantity, BigDecimal avgCost, BigDecimal realized, BigDecimal lastPrice) {}
        List<Row> rows = jdbc.sql("""
                SELECT h.symbol, i.name, i.sector, h.quantity, h.avg_cost, h.realized_pnl AS realized, i.last_price
                FROM holdings h JOIN instruments i ON i.symbol = h.symbol
                WHERE h.customer_id = :c AND (h.quantity > 0 OR h.realized_pnl <> 0)
                ORDER BY h.symbol
                """).param("c", actor.id()).query(Row.class).list();
        Map<String, BigDecimal> prev = new HashMap<>();
        market.instruments().forEach(i -> prev.put(i.symbol(), i.prevClose()));

        BigDecimal mv = BigDecimal.ZERO, cost = BigDecimal.ZERO, realized = BigDecimal.ZERO, day = BigDecimal.ZERO;
        List<Holding> tmp = new ArrayList<>();
        for (Row r : rows) {
            Position p = new Position(r.quantity(), r.avgCost(), r.realized());
            BigDecimal value = PortfolioMath.marketValue(p, r.lastPrice());
            BigDecimal unreal = PortfolioMath.unrealized(p, r.lastPrice());
            BigDecimal dc = r.quantity().multiply(r.lastPrice().subtract(prev.getOrDefault(r.symbol(), r.lastPrice()))).setScale(2, RoundingMode.HALF_EVEN);
            tmp.add(new Holding(r.symbol(), r.name(), r.sector(), r.quantity(), r.avgCost().setScale(2, RoundingMode.HALF_EVEN), r.lastPrice(),
                    value, p.costBasis(), unreal, PortfolioMath.returnPct(unreal, p.costBasis()),
                    r.realized().setScale(2, RoundingMode.HALF_EVEN), dc, BigDecimal.ZERO));
            mv = mv.add(value);
            cost = cost.add(p.costBasis());
            realized = realized.add(r.realized());
            day = day.add(dc);
        }
        final BigDecimal total = mv;
        List<Holding> holdings = tmp.stream().map(h -> new Holding(h.symbol(), h.name(), h.sector(), h.quantity(), h.avgCost(), h.lastPrice(),
                h.marketValue(), h.costBasis(), h.unrealized(), h.unrealizedPct(), h.realized(), h.dayChange(), pct(h.marketValue(), total))).toList();

        Map<String, BigDecimal> sectors = new LinkedHashMap<>();
        holdings.stream().filter(h -> h.quantity().signum() > 0)
                .forEach(h -> sectors.merge(h.sector(), h.marketValue(), BigDecimal::add));
        List<Slice> bySector = sectors.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .map(e -> new Slice(e.getKey(), e.getValue(), pct(e.getValue(), total))).toList();

        BigDecimal unrealized = mv.subtract(cost);
        return new Portfolio(mv, cost, unrealized, PortfolioMath.returnPct(unrealized, cost),
                realized.setScale(2, RoundingMode.HALF_EVEN), day, holdings, bySector);
    }

    /**
     * Daily portfolio value and invested cost, rebuilt by replaying filled orders against
     * daily closes. Nothing is stored; the history is always consistent with the order book.
     */
    public List<Point> performance(Actor actor, int days, ZoneId zone) {
        record Fill(String symbol, String side, BigDecimal quantity, BigDecimal fillPrice, LocalDate day) {}
        List<Fill> fills = jdbc.sql("""
                SELECT symbol, side, quantity, fill_price, (created_at AT TIME ZONE :z)::date AS day
                FROM orders WHERE customer_id = :c AND status = 'FILLED' ORDER BY created_at
                """).param("z", zone.getId()).param("c", actor.id()).query(Fill.class).list();
        if (fills.isEmpty()) return List.of();

        LocalDate end = market.today();
        LocalDate start = end.minusDays(days);
        LocalDate first = fills.get(0).day();
        if (first.isAfter(start)) start = first;
        Map<String, List<Close>> closes = market.closes(fills.stream().map(Fill::symbol).distinct().toList(), start);

        Map<String, Position> book = new HashMap<>();
        Map<String, Integer> cursor = new HashMap<>();
        Map<String, BigDecimal> lastClose = new HashMap<>();
        int fi = 0;
        List<Point> out = new ArrayList<>();
        for (LocalDate d = fills.get(0).day().isBefore(start) ? fills.get(0).day() : start; !d.isAfter(end); d = d.plusDays(1)) {
            while (fi < fills.size() && !fills.get(fi).day().isAfter(d)) {
                Fill f = fills.get(fi++);
                Position p = book.getOrDefault(f.symbol(), Position.EMPTY);
                book.put(f.symbol(), "BUY".equals(f.side()) ? PortfolioMath.buy(p, f.quantity(), f.fillPrice()) : PortfolioMath.sell(p, f.quantity(), f.fillPrice()));
                lastClose.putIfAbsent(f.symbol(), f.fillPrice());
            }
            if (d.isBefore(start)) continue;
            BigDecimal value = BigDecimal.ZERO, invested = BigDecimal.ZERO;
            for (var e : book.entrySet()) {
                List<Close> cs = closes.getOrDefault(e.getKey(), List.of());
                int i = cursor.getOrDefault(e.getKey(), 0);
                while (i < cs.size() && !cs.get(i).date().isAfter(d)) { lastClose.put(e.getKey(), cs.get(i).price()); i++; }
                cursor.put(e.getKey(), i);
                value = value.add(PortfolioMath.marketValue(e.getValue(), lastClose.getOrDefault(e.getKey(), BigDecimal.ZERO)));
                invested = invested.add(e.getValue().costBasis());
            }
            out.add(new Point(d, value, invested));
        }
        return out;
    }

    private static BigDecimal pct(BigDecimal part, BigDecimal total) {
        return total.signum() == 0 ? BigDecimal.ZERO : part.multiply(BigDecimal.valueOf(100)).divide(total, 1, RoundingMode.HALF_EVEN);
    }
}
