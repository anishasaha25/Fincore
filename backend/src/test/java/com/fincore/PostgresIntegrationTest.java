package com.fincore;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Starts one real PostgreSQL 16 server (native binaries, no Docker) for the whole test JVM.
 * Flyway applies the production migrations to it, so tests run against the real schema,
 * constraints, triggers and locking behaviour.
 */
@SpringBootTest(properties = {
        "fincore.security.jwt-secret=test-only-secret-not-used-anywhere-else-0123456789",
        "spring.datasource.hikari.maximum-pool-size=20",
        "spring.datasource.hikari.connection-timeout=30000",
        "fincore.market.feed-enabled=false",
        // Tests never call a real AI provider, even if GROQ_API_KEY is set in the shell.
        "fincore.ai.api-key=",
        "fincore.ai.categorize-initial-delay-ms=3600000",
})
public abstract class PostgresIntegrationTest {
    static final EmbeddedPostgres PG;

    static {
        try {
            PG = EmbeddedPostgres.builder().setServerConfig("max_connections", "200").start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { PG.close(); } catch (IOException ignored) { }
            }));
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl("postgres", "postgres"));
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "");
    }
}
