package com.vectorflow.admin;

import com.vectorflow.audit.AuditLog;
import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Role;
import com.vectorflow.model.User;
import com.vectorflow.repository.UserRepository;
import com.vectorflow.service.InputValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Account management for admins: list, create, reset passwords, delete.
 * Role changes go through {@code AuthService.assignRole}.
 */
@Service
@RequiredArgsConstructor
public class UserAdminService {

    /** No 0/O, 1/l/I: temporary passwords are read aloud or copied by hand. */
    private static final String LETTERS = "abcdefghijkmnpqrstuvwxyz";
    private static final String DIGITS = "23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    public record UserAccount(String id, String email, String role, String createdAt, String lastLoginAt,
                              long documentCount, long conversationCount) {}

    /** A new or reset account; {@code temporaryPassword} is shown once and never stored in plain text. */
    public record AccountWithPassword(UserAccount user, String temporaryPassword) {}

    @Transactional(readOnly = true)
    public List<UserAccount> list() {
        return jdbc.query("""
                SELECT u.id, u.email, u.role, u.created_at, u.last_login_at,
                       (SELECT count(*) FROM documents d WHERE d.user_id = u.id)     AS documents,
                       (SELECT count(*) FROM conversations c WHERE c.user_id = u.id) AS conversations
                  FROM users u
                 ORDER BY u.created_at DESC NULLS LAST, u.email
                """, (rs, i) -> new UserAccount(
                rs.getString("id"), rs.getString("email"), rs.getString("role"),
                iso(rs.getTimestamp("created_at")), iso(rs.getTimestamp("last_login_at")),
                rs.getLong("documents"), rs.getLong("conversations")));
    }

    /**
     * Create an account. With no password, a temporary one is generated and returned
     * once so the admin can hand it over; the user can change it in Account settings.
     */
    @Transactional
    public AccountWithPassword create(User admin, String rawEmail, String roleName, String password) {
        String email = InputValidator.normalizeEmail(rawEmail);
        Role role = parseRole(roleName == null || roleName.isBlank() ? "VIEWER" : roleName);
        boolean generated = password == null || password.isEmpty();
        String secret = generated ? temporaryPassword() : password;
        InputValidator.validatePassword(secret, email);
        if (users.existsByEmailIgnoreCase(email)) {
            throw GatewayException.badRequest("A user with this email already exists");
        }
        User user = User.builder().email(email).passwordHash(encoder.encode(secret)).role(role).build();
        try {
            user = users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw GatewayException.badRequest("A user with this email already exists");
        }
        audit.event("USER_CREATED", "by", admin.getEmail(), "user", email, "role", role);
        return new AccountWithPassword(account(user), generated ? secret : null);
    }

    /** Replace a user's password with a temporary one and sign them out everywhere. */
    @Transactional
    public AccountWithPassword resetPassword(User admin, String userId) {
        User user = find(userId);
        if (user.getId().equals(admin.getId())) {
            throw GatewayException.badRequest("Change your own password in Account settings");
        }
        String secret = temporaryPassword();
        user.setPasswordHash(encoder.encode(secret));
        user.setPasswordChangedAt(LocalDateTime.now());
        users.save(user);
        audit.event("PASSWORD_RESET", "by", admin.getEmail(), "user", user.getEmail());
        return new AccountWithPassword(account(user), secret);
    }

    /**
     * Delete an account. Its chats go with it; documents it uploaded stay available
     * to everyone (they just lose their owner).
     */
    @Transactional
    public void delete(User admin, String userId) {
        User user = find(userId);
        if (user.getId().equals(admin.getId())) {
            throw GatewayException.badRequest("You can't delete your own account");
        }
        users.delete(user);
        audit.event("USER_DELETED", "by", admin.getEmail(), "user", user.getEmail(), "role", user.getRole());
    }

    static String temporaryPassword() {
        // 4 groups of 4, e.g. "kpxe-7r2m-qd9w-b4tn": ~75 bits, always letters and digits.
        while (true) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                if (i > 0 && i % 4 == 0) {
                    sb.append('-');
                }
                String pool = RANDOM.nextInt(3) == 0 ? DIGITS : LETTERS;
                sb.append(pool.charAt(RANDOM.nextInt(pool.length())));
            }
            String candidate = sb.toString();
            if (candidate.matches(".*\\d.*") && candidate.matches(".*[a-z].*")) {
                return candidate;
            }
        }
    }

    private User find(String userId) {
        UUID id = InputValidator.uuid(userId, "userId");
        return users.findById(id).orElseThrow(() -> GatewayException.notFound("User not found"));
    }

    private static Role parseRole(String name) {
        try {
            return Role.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw GatewayException.badRequest("Invalid role: " + name + ". Valid roles: VIEWER, EDITOR, ADMIN");
        }
    }

    private static UserAccount account(User u) {
        return new UserAccount(u.getId() == null ? null : u.getId().toString(), u.getEmail(), u.getRole().name(),
                u.getCreatedAt() == null ? null : u.getCreatedAt().toString(),
                u.getLastLoginAt() == null ? null : u.getLastLoginAt().toString(), 0, 0);
    }

    private static String iso(Timestamp t) {
        return t == null ? null : t.toLocalDateTime().toString();
    }
}
