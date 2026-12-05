package com.fincore.invest;

import com.fincore.banking.BankingProperties;
import com.fincore.identity.Principals;
import com.fincore.payments.IdempotencyStore;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Investments")
@Validated
@RestController
public class InvestController {
    public record OrderRequest(@NotNull Long accountId, @NotBlank @Pattern(regexp = "^[A-Za-z]{1,16}$") String symbol,
                               @NotBlank @Pattern(regexp = "BUY|SELL") String side,
                               @NotNull @Min(1) @Max(100_000) Integer quantity) {}

    private final MarketService market;
    private final TradeService trades;
    private final PortfolioService portfolio;
    private final BankingProperties props;

    public InvestController(MarketService market, TradeService trades, PortfolioService portfolio, BankingProperties props) {
        this.market = market;
        this.trades = trades;
        this.portfolio = portfolio;
        this.props = props;
    }

    @GetMapping("/api/market/instruments")
    public List<MarketService.Instrument> instruments() { return market.instruments(); }

    @GetMapping("/api/market/instruments/{symbol}/history")
    public List<MarketService.Close> history(@PathVariable String symbol, @RequestParam(defaultValue = "90") @Min(5) @Max(365) int days) {
        return market.history(symbol.toUpperCase(), days);
    }

    @PostMapping("/api/invest/orders")
    public ResponseEntity<String> order(@AuthenticationPrincipal Jwt jwt,
                                        @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                        @Valid @RequestBody OrderRequest r) {
        var o = trades.place(Principals.actor(jwt), IdempotencyStore.validate(key),
                new TradeService.OrderCommand(r.accountId(), r.symbol(), r.side(), r.quantity()));
        return ResponseEntity.status(HttpStatus.valueOf(o.status()))
                .contentType(o.status() >= 400 ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON)
                .header("Idempotent-Replayed", Boolean.toString(o.replayed()))
                .body(o.body());
    }

    @GetMapping("/api/invest/orders")
    public List<TradeService.OrderView> orders(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        return trades.recent(Principals.actor(jwt), limit);
    }

    @GetMapping("/api/invest/portfolio")
    public PortfolioService.Portfolio portfolio(@AuthenticationPrincipal Jwt jwt) {
        return portfolio.portfolio(Principals.actor(jwt));
    }

    @GetMapping("/api/invest/performance")
    public List<PortfolioService.Point> performance(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "90") @Min(7) @Max(365) int days) {
        return portfolio.performance(Principals.actor(jwt), days, props.businessZone());
    }
}
