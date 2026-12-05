package com.fincore.banking;

import com.fincore.banking.AccountRepository.Account;
import com.fincore.banking.AccountRepository.Entry;
import com.fincore.banking.AccountRepository.Limits;
import com.fincore.common.Money;
import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Accounts")
@Validated
@RestController
@RequestMapping("/api/accounts")
public class AccountController {
    public record OpenRequest(@NotBlank String kind) {}
    public record LimitsRequest(
            @NotNull @DecimalMin("1.00") @Digits(integer = 15, fraction = 2) BigDecimal dailyLimit,
            @NotNull @DecimalMin("1.00") @Digits(integer = 15, fraction = 2) BigDecimal perTxnLimit) {}
    public record AccountView(long id, String number, String kind, String currency, BigDecimal balance,
                              String status, OffsetDateTime createdAt) {
        static AccountView of(Account a) {
            return new AccountView(a.id(), a.number(), a.kind(), a.currency(), Money.of(a.balance()), a.status(), a.createdAt());
        }
    }
    public record EntryPage(List<Entry> items, Long nextBefore) {}

    private final AccountService service;
    private final AccountRepository repo;

    public AccountController(AccountService service, AccountRepository repo) {
        this.service = service;
        this.repo = repo;
    }

    @GetMapping
    public List<AccountView> list(@AuthenticationPrincipal Jwt jwt) {
        return service.list(Principals.actor(jwt)).stream().map(AccountView::of).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountView open(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody OpenRequest r) {
        return AccountView.of(service.open(Principals.actor(jwt), r.kind()));
    }

    @GetMapping("/{id}")
    public AccountView get(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return AccountView.of(service.owned(Principals.actor(jwt), id));
    }

    @GetMapping("/{id}/entries")
    public EntryPage entries(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
                             @RequestParam(required = false) Long before,
                             @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
        Account a = service.owned(Principals.actor(jwt), id);
        List<Entry> items = repo.entries(a.id(), before, size);
        Long next = items.size() == size ? items.get(items.size() - 1).id() : null;
        return new EntryPage(items, next);
    }

    @GetMapping("/{id}/limits")
    public Limits limits(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return service.limits(service.owned(Principals.actor(jwt), id).id());
    }

    @PutMapping("/{id}/limits")
    public Limits updateLimits(@AuthenticationPrincipal Jwt jwt, @PathVariable long id, @Valid @RequestBody LimitsRequest r) {
        return service.updateLimits(Principals.actor(jwt), id, r.dailyLimit(), r.perTxnLimit());
    }
}
