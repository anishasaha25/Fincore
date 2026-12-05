package com.fincore.identity;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Security settings. The JWT secret has no default: it must come from the environment
 * (FINCORE_JWT_SECRET) and the app refuses to start if it is shorter than 256 bits.
 */
@Validated
@ConfigurationProperties(prefix = "fincore.security")
public record SecurityProperties(
        @NotBlank String jwtSecret,
        @NotBlank String issuer,
        Duration accessTtl,
        Duration refreshTtl,
        int maxFailedLogins,
        Duration lockout,
        List<String> corsOrigins) {

    public SecurityProperties {
        if (jwtSecret != null && jwtSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("fincore.security.jwt-secret must be at least 32 bytes");
        }
        if (accessTtl == null) accessTtl = Duration.ofMinutes(15);
        if (refreshTtl == null) refreshTtl = Duration.ofDays(7);
        if (maxFailedLogins <= 0) maxFailedLogins = 5;
        if (lockout == null) lockout = Duration.ofMinutes(15);
        if (corsOrigins == null) corsOrigins = List.of();
    }
}
