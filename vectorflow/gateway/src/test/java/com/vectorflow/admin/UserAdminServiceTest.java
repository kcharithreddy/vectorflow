package com.vectorflow.admin;

import com.vectorflow.audit.AuditLog;
import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Role;
import com.vectorflow.model.User;
import com.vectorflow.repository.UserRepository;
import com.vectorflow.security.AccountUserDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDateTime;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UserAdminServiceTest {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private UserRepository users;
    private UserAdminService service;
    private final User admin = User.builder().id(UUID.randomUUID()).email("boss@example.com").role(Role.ADMIN).build();
    private User bob;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        service = new UserAdminService(users, encoder, mock(JdbcTemplate.class), new AuditLog());
        bob = User.builder().id(UUID.randomUUID()).email("bob@example.com").role(Role.VIEWER)
                .passwordHash(encoder.encode("bob-old-pass-1")).build();
        when(users.findById(bob.getId())).thenReturn(Optional.of(bob));
        when(users.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(users.saveAndFlush(any())).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
    }

    @Test
    void createWithoutPasswordGeneratesATemporaryOneShownOnce() {
        var result = service.create(admin, " New@Example.com ", "editor", null);
        assertThat(result.user().email()).isEqualTo("new@example.com");
        assertThat(result.user().role()).isEqualTo("EDITOR");
        assertThat(result.temporaryPassword()).matches("[a-z2-9]{4}(-[a-z2-9]{4}){3}");
        verify(users).saveAndFlush(argThat(u -> encoder.matches(result.temporaryPassword(), u.getPasswordHash())));
    }

    @Test
    void createWithAPasswordReturnsNoTemporaryPassword() {
        var result = service.create(admin, "carol@example.com", null, "a-strong-pass-7");
        assertThat(result.temporaryPassword()).isNull();
        assertThat(result.user().role()).isEqualTo("VIEWER");
    }

    @Test
    void createRejectsDuplicatesWeakPasswordsAndBadRoles() {
        when(users.existsByEmailIgnoreCase("bob@example.com")).thenReturn(true);
        assertThatThrownBy(() -> service.create(admin, "bob@example.com", "VIEWER", null)).hasMessageContaining("already exists");
        assertThatThrownBy(() -> service.create(admin, "x@example.com", "VIEWER", "short")).isInstanceOf(GatewayException.class);
        assertThatThrownBy(() -> service.create(admin, "x@example.com", "OWNER", null)).hasMessageContaining("Invalid role");
    }

    @Test
    void resetGivesANewPasswordAndSignsTheUserOutEverywhere() {
        var result = service.resetPassword(admin, bob.getId().toString());
        assertThat(encoder.matches(result.temporaryPassword(), bob.getPasswordHash())).isTrue();
        assertThat(encoder.matches("bob-old-pass-1", bob.getPasswordHash())).isFalse();
        assertThat(bob.getPasswordChangedAt()).isNotNull();
        verify(users).save(bob);
    }

    @Test
    void adminsCannotResetOrDeleteThemselves() {
        assertThatThrownBy(() -> service.resetPassword(admin, admin.getId().toString())).hasMessageContaining("Account settings");
        assertThatThrownBy(() -> service.delete(admin, admin.getId().toString())).hasMessageContaining("your own account");
        verify(users, never()).delete(any());
    }

    @Test
    void deleteRemovesTheAccount() {
        service.delete(admin, bob.getId().toString());
        verify(users).delete(bob);
        assertThatThrownBy(() -> service.delete(admin, UUID.randomUUID().toString())).hasMessageContaining("not found");
        assertThatThrownBy(() -> service.delete(admin, "nope")).isInstanceOf(GatewayException.class);
    }

    @Test
    void temporaryPasswordsAreVariedAndAlwaysMixLettersAndDigits() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String p = UserAdminService.temporaryPassword();
            assertThat(p).matches(".*\\d.*").matches(".*[a-z].*").doesNotContain("0").doesNotContain("1").doesNotContain("l");
            seen.add(p);
        }
        assertThat(seen).hasSize(200);
    }

    @Test
    void tokensIssuedBeforeAPasswordChangeAreRevoked() {
        LocalDateTime changed = LocalDateTime.now().withNano(0);
        var details = new AccountUserDetails("bob@example.com", "x", List.of(), changed);
        Date at = Date.from(changed.atZone(java.time.ZoneId.systemDefault()).toInstant());
        assertThat(details.tokenRevoked(new Date(at.getTime() - 60_000))).isTrue();
        assertThat(details.tokenRevoked(at)).isFalse();                       // the token handed out by the change
        assertThat(details.tokenRevoked(new Date(at.getTime() + 5_000))).isFalse();
        assertThat(new AccountUserDetails("a@b.c", "x", List.of(), null).tokenRevoked(at)).isFalse();
    }
}
