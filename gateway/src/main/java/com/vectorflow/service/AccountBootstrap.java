package com.vectorflow.service;

import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Role;
import com.vectorflow.model.User;
import com.vectorflow.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;

/**
 * Prepares accounts for the environment the gateway runs in.
 *
 * <ul>
 *   <li>The database seeds two demo accounts with well-known passwords. With
 *       {@code DEMO_ACCOUNTS=false} they are locked at startup (their password is
 *       replaced with a random one nobody knows), so a public site can't be taken
 *       over with {@code admin123}.</li>
 *   <li>{@code ADMIN_EMAIL} + {@code ADMIN_PASSWORD} create (or update) a real admin
 *       account, so a public deployment has an admin without the demo accounts.</li>
 *   <li>In strict mode the gateway refuses to start while the demo accounts can
 *       still sign in.</li>
 * </ul>
 */
@Component
@Slf4j
public class AccountBootstrap implements ApplicationRunner {

    /** Seeded by scripts/init-db.sql, with their default passwords. */
    static final Map<String, String> DEMO_ACCOUNTS = Map.of(
            "admin@vectorflow.dev", "admin123",
            "editor@vectorflow.dev", "editor123");

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final boolean demoAccounts;
    private final boolean strict;
    private final String adminEmail;
    private final String adminPassword;

    public AccountBootstrap(
            UserRepository users,
            PasswordEncoder encoder,
            @Value("${app.accounts.demo:true}") boolean demoAccounts,
            @Value("${app.security.strict:false}") boolean strict,
            @Value("${app.accounts.admin-email:}") String adminEmail,
            @Value("${app.accounts.admin-password:}") String adminPassword) {
        this.users = users;
        this.encoder = encoder;
        this.demoAccounts = demoAccounts;
        this.strict = strict;
        this.adminEmail = adminEmail == null ? "" : adminEmail.trim();
        this.adminPassword = adminPassword == null ? "" : adminPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (demoAccounts) {
            if (strict) {
                throw new IllegalStateException(
                        "SECURITY_STRICT is on: set DEMO_ACCOUNTS=false so the demo accounts (admin123/editor123) can't sign in");
            }
        } else {
            lockDemoAccounts();
        }
        if (!adminEmail.isEmpty() || !adminPassword.isEmpty()) {
            ensureAdmin();
        }
    }

    private void lockDemoAccounts() {
        DEMO_ACCOUNTS.forEach((email, defaultPassword) -> users.findByEmailIgnoreCase(email).ifPresent(user -> {
            if (encoder.matches(defaultPassword, user.getPasswordHash())) {
                user.setPasswordHash(encoder.encode(randomSecret()));
                users.save(user);
                log.info("Demo account {} locked (DEMO_ACCOUNTS=false)", email);
            }
        }));
    }

    private void ensureAdmin() {
        if (adminEmail.isEmpty() || adminPassword.isEmpty()) {
            throw new IllegalStateException("Set both ADMIN_EMAIL and ADMIN_PASSWORD (or neither)");
        }
        String email = InputValidator.normalizeEmail(adminEmail);
        if (DEMO_ACCOUNTS.containsKey(email.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("ADMIN_EMAIL must not be one of the demo accounts");
        }
        try {
            InputValidator.validatePassword(adminPassword, email);
        } catch (GatewayException e) {
            throw new IllegalStateException("ADMIN_PASSWORD is not strong enough: " + e.getMessage());
        }
        User admin = users.findByEmailIgnoreCase(email).orElseGet(() -> User.builder().email(email).build());
        boolean changed = admin.getId() == null;
        if (admin.getRole() != Role.ADMIN) {
            admin.setRole(Role.ADMIN);
            changed = true;
        }
        // ADMIN_PASSWORD is the source of truth: changing it in .env resets the password.
        if (admin.getPasswordHash() == null || !encoder.matches(adminPassword, admin.getPasswordHash())) {
            if (admin.getPasswordHash() != null) {
                admin.setPasswordChangedAt(java.time.LocalDateTime.now()); // sign out old sessions
            }
            admin.setPasswordHash(encoder.encode(adminPassword));
            changed = true;
        }
        if (changed) {
            users.save(admin);
            log.info("Admin account {} is ready", email);
        }
    }

    private static String randomSecret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
