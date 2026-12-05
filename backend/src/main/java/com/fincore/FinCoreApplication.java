package com.fincore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Modular monolith. Each top-level package (identity, banking, payments, ...) is a module
 * that owns its tables; cross-module side effects go through the outbox, not direct calls.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class FinCoreApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinCoreApplication.class, args);
    }
}
