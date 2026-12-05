package com.fincore.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates the first ADMIN and AUDITOR from environment variables if they do not exist.
 * No credentials live in the repository; if the variables are unset nothing is created.
 */
@Component
public class StaffBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StaffBootstrap.class);
    private final CustomerRepository customers;
    private final PasswordEncoder encoder;
    private final String adminEmail, adminPassword, auditorEmail, auditorPassword;

    public StaffBootstrap(CustomerRepository customers, PasswordEncoder encoder,
                          @Value("${fincore.bootstrap.admin-email:}") String adminEmail,
                          @Value("${fincore.bootstrap.admin-password:}") String adminPassword,
                          @Value("${fincore.bootstrap.auditor-email:}") String auditorEmail,
                          @Value("${fincore.bootstrap.auditor-password:}") String auditorPassword) {
        this.customers = customers;
        this.encoder = encoder;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
        this.auditorEmail = auditorEmail;
        this.auditorPassword = auditorPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        create(adminEmail, adminPassword, "FinCore Admin", "ADMIN");
        create(auditorEmail, auditorPassword, "FinCore Auditor", "AUDITOR");
    }

    private void create(String email, String password, String name, String role) {
        if (email.isBlank() || password.isBlank() || customers.emailExists(email)) return;
        if (password.length() < 12) throw new IllegalStateException(role + " bootstrap password must be at least 12 characters");
        customers.insert(email, encoder.encode(password), name, role);
        log.info("bootstrapped {} account", role);
    }
}
