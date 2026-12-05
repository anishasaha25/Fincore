package com.fincore.invest;

import com.fincore.banking.BankingProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Simulated market. price_ticks holds one closing price per instrument per business day;
 * the live feed moves last_price and keeps today's close in step with it.
 */
@Service
@Order(10)
public class MarketService implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(MarketService.class);

    public record Instrument(String symbol, String name, String sector, BigDecimal lastPrice, BigDecimal prevClose,
                             BigDecimal changePct, List<BigDecimal> closes) {}
    public record Close(LocalDate date, BigDecimal price) {}

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final BankingProperties props;

    public MarketService(JdbcClient jdbc, JdbcTemplate template, BankingProperties props) {
        this.jdbc = jdbc;
        this.template = template;
        this.props = props;
    }

    public LocalDate today() { return LocalDate.now(props.businessZone()); }

    private Timestamp dayStart(LocalDate d) { return Timestamp.from(d.atStartOfDay(props.businessZone()).toInstant()); }

    public List<Instrument> instruments() {
        record Row(String symbol, String name, String sector, BigDecimal lastPrice) {}
        List<Row> rows = jdbc.sql("SELECT symbol, name, sector, last_price FROM instruments ORDER BY symbol").query(Row.class).list();
        Map<String, List<BigDecimal>> closes = new LinkedHashMap<>();
        jdbc.sql("SELECT symbol, price FROM price_ticks WHERE at >= :from ORDER BY symbol, at")
                .param("from", dayStart(today().minusDays(30)))
                .query((rs, i) -> { closes.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getBigDecimal(2)); return null; })
                .list();
        return rows.stream().map(r -> {
            List<BigDecimal> c = closes.getOrDefault(r.symbol(), List.of());
            BigDecimal prev = c.size() >= 2 ? c.get(c.size() - 2) : r.lastPrice();
            BigDecimal pct = r.lastPrice().subtract(prev).multiply(BigDecimal.valueOf(100)).divide(prev, 2, RoundingMode.HALF_EVEN);
            return new Instrument(r.symbol(), r.name(), r.sector(), r.lastPrice(), prev, pct, c);
        }).toList();
    }

    public List<Close> history(String symbol, int days) {
        return jdbc.sql("SELECT (at AT TIME ZONE :z)::date AS date, price FROM price_ticks WHERE symbol = :s AND at >= :from ORDER BY at")
                .param("z", props.businessZone().getId()).param("s", symbol).param("from", dayStart(today().minusDays(days)))
                .query(Close.class).list();
    }

    /** Daily closes for many symbols from {@code from} (inclusive), plus the last close before it. */
    public Map<String, List<Close>> closes(List<String> symbols, LocalDate from) {
        Map<String, List<Close>> out = new LinkedHashMap<>();
        if (symbols.isEmpty()) return out;
        jdbc.sql("""
                SELECT symbol, (at AT TIME ZONE :z)::date AS date, price FROM price_ticks
                WHERE symbol IN (:syms) AND at >= CAST(:from AS timestamptz) - interval '10 days' ORDER BY symbol, at
                """)
                .param("z", props.businessZone().getId()).param("syms", symbols).param("from", dayStart(from))
                .query((rs, i) -> { out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                        .add(new Close(rs.getObject(2, LocalDate.class), rs.getBigDecimal(3))); return null; })
                .list();
        return out;
    }

    public BigDecimal lastPrice(String symbol) {
        return jdbc.sql("SELECT last_price FROM instruments WHERE symbol = :s").param("s", symbol).query(BigDecimal.class)
                .optional().orElseThrow(() -> com.fincore.common.ApiException.notFound("Instrument"));
    }

    /** One random-walk step for every instrument; today's close follows the last price. */
    @Transactional
    public void tick(Random rnd) {
        record Row(String symbol, BigDecimal lastPrice) {}
        List<Row> rows = jdbc.sql("SELECT symbol, last_price FROM instruments").query(Row.class).list();
        Timestamp todayAt = dayStart(today());
        for (Row r : rows) {
            double step = Math.exp(rnd.nextGaussian() * 0.0012);
            BigDecimal p = r.lastPrice().multiply(BigDecimal.valueOf(step)).setScale(2, RoundingMode.HALF_EVEN).max(BigDecimal.ONE);
            jdbc.sql("UPDATE instruments SET last_price = :p, updated_at = now() WHERE symbol = :s").param("p", p).param("s", r.symbol()).update();
            jdbc.sql("""
                    INSERT INTO price_ticks (symbol, at, price) VALUES (:s, :at, :p)
                    ON CONFLICT (symbol, at) DO UPDATE SET price = EXCLUDED.price
                    """).param("s", r.symbol()).param("at", todayAt).param("p", p).update();
        }
    }

    /** First start: generate a year of daily closes ending at today's price (deterministic per symbol). */
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        long existing = jdbc.sql("SELECT count(*) FROM price_ticks").query(Long.class).single();
        if (existing > 0) return;
        record Row(String symbol, BigDecimal lastPrice) {}
        List<Row> rows = jdbc.sql("SELECT symbol, last_price FROM instruments").query(Row.class).list();
        List<Object[]> batch = new ArrayList<>();
        LocalDate today = today();
        for (Row r : rows) {
            Random rnd = new Random(r.symbol().hashCode());
            double price = r.lastPrice().doubleValue();
            for (int d = 0; d <= 365; d++) {
                LocalDate date = today.minusDays(d);
                batch.add(new Object[] { r.symbol(), dayStart(date), BigDecimal.valueOf(price).setScale(2, RoundingMode.HALF_EVEN) });
                price = price / Math.exp(0.0004 + rnd.nextGaussian() * 0.014); // walk backwards with slight upward drift
            }
        }
        template.batchUpdate("INSERT INTO price_ticks (symbol, at, price) VALUES (?, ?, ?)", batch);
        log.info("backfilled {} daily closes for {} instruments", batch.size(), rows.size());
    }

}
