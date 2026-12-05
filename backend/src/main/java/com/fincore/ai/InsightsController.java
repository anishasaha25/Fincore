package com.fincore.ai;

import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Insights")
@Validated
@RestController
@RequestMapping("/api/insights")
public class InsightsController {
    private final SpendingService spending;

    public InsightsController(SpendingService spending) { this.spending = spending; }

    /** Spending by category for the last {@code days} days, against the {@code days} before that. */
    @GetMapping("/spending")
    public SpendingService.Spending spending(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "30") @Min(7) @Max(365) int days) {
        return spending.spending(Principals.actor(jwt).id(), days);
    }
}
