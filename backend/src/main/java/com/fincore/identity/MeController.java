package com.fincore.identity;

import com.fincore.common.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Auth")
@RestController
public class MeController {
    public record Me(long id, String email, String fullName, String role, String status) {}

    private final CustomerRepository customers;

    public MeController(CustomerRepository customers) { this.customers = customers; }

    @GetMapping("/api/me")
    public Me me(@AuthenticationPrincipal Jwt jwt) {
        var c = customers.findById(Long.parseLong(jwt.getSubject())).orElseThrow(() -> ApiException.notFound("Profile"));
        return new Me(c.id(), c.email(), c.fullName(), c.role(), c.status());
    }
}
