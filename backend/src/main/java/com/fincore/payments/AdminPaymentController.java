package com.fincore.payments;

import com.fincore.identity.Principals;
import com.fincore.payments.PaymentService.TransferView;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN only (enforced by URL rule in SecurityConfig). */
@Tag(name = "Admin · Payments")
@RestController
@RequestMapping("/api/admin")
public class AdminPaymentController {
    public record DepositRequest(@NotNull @Positive @Digits(integer = 15, fraction = 2) BigDecimal amount,
                                 @Size(max = 140) String reference) {}
    public record ReverseRequest(@NotBlank @Size(max = 100) String reason) {}

    private final PaymentService payments;

    public AdminPaymentController(PaymentService payments) { this.payments = payments; }

    @PostMapping("/accounts/{id}/deposits")
    public ResponseEntity<String> deposit(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
                                          @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                          @Valid @RequestBody DepositRequest r) {
        return TransferController.render(payments.deposit(Principals.actor(jwt), IdempotencyStore.validate(key), id, r.amount(), r.reference()));
    }

    @PostMapping("/transactions/{id}/reversal")
    public ResponseEntity<TransferView> reverse(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                                @Valid @RequestBody ReverseRequest r) {
        return ResponseEntity.status(201).body(payments.reverse(Principals.actor(jwt), id, r.reason()));
    }
}
