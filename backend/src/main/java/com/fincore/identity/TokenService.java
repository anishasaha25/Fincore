package com.fincore.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Short-lived signed access tokens plus opaque, rotating, hashed refresh tokens. */
@Service
public class TokenService {
    public record Tokens(String accessToken, String refreshToken, long expiresIn, String tokenType) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private final JwtEncoder encoder;
    private final JdbcClient jdbc;
    private final SecurityProperties props;

    public TokenService(JwtEncoder encoder, JdbcClient jdbc, SecurityProperties props) {
        this.encoder = encoder;
        this.jdbc = jdbc;
        this.props = props;
    }

    public Tokens issue(long customerId, String role) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.issuer())
                .subject(Long.toString(customerId))
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiresAt(now.plus(props.accessTtl()))
                .claim("roles", List.of(role))
                .build();
        String access = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        String refresh = newOpaqueToken();
        jdbc.sql("INSERT INTO refresh_tokens (customer_id, token_hash, expires_at) VALUES (:c, :h, :e)")
                .param("c", customerId).param("h", sha256(refresh)).param("e", Timestamp.from(now.plus(props.refreshTtl())))
                .update();
        return new Tokens(access, refresh, props.accessTtl().toSeconds(), "Bearer");
    }

    public static String newOpaqueToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
