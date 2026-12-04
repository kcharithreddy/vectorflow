package com.vectorflow.service;

import com.vectorflow.audit.AuditLog;
import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Role;
import com.vectorflow.model.User;
import com.vectorflow.ratelimit.RateLimiter;
import com.vectorflow.repository.UserRepository;
import com.vectorflow.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AccountBootstrapTest {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private UserRepository users;
    private User demoAdmin;
    private User demoEditor;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        demoAdmin = User.builder().id(UUID.randomUUID()).email("admin@vectorflow.dev")
                .passwordHash(encoder.encode("admin123")).role(Role.ADMIN).build();
        demoEditor = User.builder().id(UUID.randomUUID()).email("editor@vectorflow.dev")
                .passwordHash(encoder.encode("a-custom-password-9")).role(Role.EDITOR).build();
        when(users.findByEmailIgnoreCase("admin@vectorflow.dev")).thenReturn(Optional.of(demoAdmin));
        when(users.findByEmailIgnoreCase("editor@vectorflow.dev")).thenReturn(Optional.of(demoEditor));
        when(users.findByEmailIgnoreCase("owner@example.com")).thenReturn(Optional.empty());
    }

    private AccountBootstrap bootstrap(boolean demo, boolean strict, String email, String password) {
        return new AccountBootstrap(users, encoder, demo, strict, email, password);
    }

    @Test
    void demoAccountsStayUsableByDefault() {
        bootstrap(true, false, "", "").run(null);
        assertThat(encoder.matches("admin123", demoAdmin.getPasswordHash())).isTrue();
        verify(users, never()).save(any());
    }

    @Test
    void disablingDemoAccountsLocksTheDefaultPasswords() {
        bootstrap(false, false, "", "").run(null);
        assertThat(encoder.matches("admin123", demoAdmin.getPasswordHash())).isFalse();
        verify(users).save(demoAdmin);
        // A demo account whose password was already changed is left alone.
        assertThat(encoder.matches("a-custom-password-9", demoEditor.getPasswordHash())).isTrue();
        verify(users, never()).save(demoEditor);
    }

    @Test
    void strictModeRefusesUsableDemoAccounts() {
        assertThatThrownBy(() -> bootstrap(true, true, "", "").run(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DEMO_ACCOUNTS=false");
        bootstrap(false, true, "", "").run(null); // fine once they are off
    }

    @Test
    void createsTheConfiguredAdmin() {
        bootstrap(false, true, " Owner@Example.com ", "a-strong-pass-7").run(null);
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users, atLeastOnce()).save(saved.capture());
        User owner = saved.getAllValues().stream().filter(u -> u.getEmail().equals("owner@example.com")).findFirst().orElseThrow();
        assertThat(owner.getRole()).isEqualTo(Role.ADMIN);
        assertThat(encoder.matches("a-strong-pass-7", owner.getPasswordHash())).isTrue();
    }

    @Test
    void promotesAnExistingUserAndResetsThePasswordFromSettings() {
        User existing = User.builder().id(UUID.randomUUID()).email("owner@example.com")
                .passwordHash(encoder.encode("old-pass-123")).role(Role.VIEWER).build();
        when(users.findByEmailIgnoreCase("owner@example.com")).thenReturn(Optional.of(existing));
        bootstrap(false, false, "owner@example.com", "new-pass-456").run(null);
        assertThat(existing.getRole()).isEqualTo(Role.ADMIN);
        assertThat(encoder.matches("new-pass-456", existing.getPasswordHash())).isTrue();
        verify(users).save(existing);
    }

    @Test
    void rejectsIncompleteOrWeakAdminSettings() {
        assertThatThrownBy(() -> bootstrap(false, false, "owner@example.com", "").run(null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> bootstrap(false, false, "admin@vectorflow.dev", "a-strong-pass-7").run(null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> bootstrap(false, false, "owner@example.com", "short").run(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ADMIN_PASSWORD");
    }

    @Test
    void closedRegistrationRejectsSignUps() {
        JwtTokenProvider jwt = new JwtTokenProvider("0123456789abcdef0123456789abcdef", 60_000);
        jwt.init();
        AuthService auth = new AuthService(users, encoder, jwt, mock(RateLimiter.class), new AuditLog());
        auth.setRegistrationOpen(false);
        assertThatThrownBy(() -> auth.register("new@example.com", "a-strong-pass-7", "ip"))
                .isInstanceOf(GatewayException.class).hasMessageContaining("Sign-ups are closed");
        verify(users, never()).saveAndFlush(any());
        verify(users, never()).existsByEmailIgnoreCase(anyString());
    }
}
