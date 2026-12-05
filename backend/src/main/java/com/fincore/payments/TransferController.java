package com.fincore.payments;

import com.fincore.ai.SpendingService;
import com.fincore.identity.Principals;
import com.fincore.payments.PaymentService.Outcome;
import com.fincore.payments.PaymentService.TransferCommand;
import com.fincore.payments.PaymentService.TransferView;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Transfers")
@Validated
@RestController
@RequestMapping("/api/transfers")
public class TransferController {
    public record TransferRequest(
            @NotNull @Positive Long fromAccountId,
            @NotNull @Positive Long toAccountId,
            @NotNull @Positive @Digits(integer = 15, fraction = 2) BigDecimal amount,
            @Size(max = 140) String reference) {}

    private final PaymentService payments;
    private final SpendingService spending;

    public TransferController(PaymentService payments, SpendingService spending) {
        this.payments = payments;
        this.spending = spending;
    }

    @PostMapping
    public ResponseEntity<String> create(@AuthenticationPrincipal Jwt jwt,
                                         @Parameter(required = true) @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                         @Valid @RequestBody TransferRequest r) {
        Outcome o = payments.transfer(Principals.actor(jwt), IdempotencyStore.validate(key),
                new TransferCommand(r.fromAccountId(), r.toAccountId(), r.amount(), r.reference()));
        return render(o);
    }

    @GetMapping("/{id}")
    public TransferView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return withCategories(List.of(payments.get(Principals.actor(jwt), id))).getFirst();
    }

    @GetMapping
    public List<TransferView> recent(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        return withCategories(payments.recent(Principals.actor(jwt), limit));
    }

    private List<TransferView> withCategories(List<TransferView> views) {
        var cats = spending.categories(views.stream().map(TransferView::id).toList());
        return views.stream().map(v -> {
            var c = cats.get(v.id());
            return c == null ? v : v.withCategory(c.category(), c.source());
        }).toList();
    }

    /** Replays the stored body byte-for-byte; Idempotent-Replayed tells the client it was a retry. */
    static ResponseEntity<String> render(Outcome o) {
        MediaType type = o.status() >= 400 ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON;
        return ResponseEntity.status(HttpStatus.valueOf(o.status()))
                .contentType(type)
                .header("Idempotent-Replayed", Boolean.toString(o.replayed()))
                .body(o.body());
    }
}
