package com.vectorflow.admin;

import com.vectorflow.model.Role;
import com.vectorflow.model.User;
import com.vectorflow.security.GraphQlAuthGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UsageStatsTest {

    private JdbcTemplate jdbc;
    private UsageStatsService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        service = new UsageStatsService(jdbc);
        Map<String, Object> totals = new HashMap<>(Map.of("users", 4L, "documents", 7L, "conversations", 9L,
                "questions", 30L, "answers", 29L, "shared", 1L, "helpful", 2L, "not_helpful", 1L, "active_users", 3L));
        when(jdbc.queryForMap(anyString())).thenReturn(totals);
        when(jdbc.query(anyString(), any(RowMapper.class), anyInt())).thenReturn(List.of());
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
    }

    @Test
    void totalsAndSatisfaction() {
        var stats = service.stats(14);
        assertThat(stats.questions()).isEqualTo(30);
        assertThat(stats.activeUsers7d()).isEqualTo(3);
        assertThat(stats.satisfaction()).isEqualTo(0.667);
    }

    @Test
    @SuppressWarnings("unchecked")
    void daysAreClampedAndNoFeedbackMeansNoSatisfaction() {
        when(jdbc.queryForMap(anyString())).thenReturn(Map.of("helpful", 0L, "not_helpful", 0L));
        var stats = service.stats(10_000);
        assertThat(stats.days()).isEqualTo(UsageStatsService.MAX_DAYS);
        verify(jdbc).query(contains("generate_series"), any(RowMapper.class), eq(UsageStatsService.MAX_DAYS));
        assertThat(stats.satisfaction()).isNull();
        assertThat(service.stats(-3).days()).isEqualTo(1);
    }

    @Test
    void longTextIsExcerpted() {
        assertThat(UsageStatsService.excerpt("a  b\n c")).isEqualTo("a b c");
        assertThat(UsageStatsService.excerpt("x".repeat(1000))).hasSize(UsageStatsService.EXCERPT).endsWith("…");
        assertThat(UsageStatsService.excerpt(null)).isNull();
    }

    @Test
    void onlyAdminsCanSeeTheDashboard() {
        GraphQlAuthGuard guard = mock(GraphQlAuthGuard.class);
        var resolver = new UsageStatsResolver(guard, service);
        when(guard.requireRole(Role.ADMIN)).thenThrow(new AccessDeniedException("Access denied. Required role: ADMIN"));
        assertThatThrownBy(() -> resolver.usageStats(14)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(jdbc);

        reset(guard);
        when(guard.requireRole(Role.ADMIN)).thenReturn(User.builder().id(UUID.randomUUID()).role(Role.ADMIN).build());
        assertThat(resolver.usageStats(null).days()).isEqualTo(14);
    }
}
