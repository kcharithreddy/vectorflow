package com.vectorflow.audit;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuditLogTest {

    @Test
    void cleansValuesToPreventLogInjection() {
        assertThat(AuditLog.clean("evil\nevent=LOGIN_SUCCESS")).isEqualTo("evil_event=LOGIN_SUCCESS");
        assertThat(AuditLog.clean("two words")).isEqualTo("\"two words\"");
        assertThat(AuditLog.clean(null)).isEqualTo("-");
    }

    @Test
    void everyEventIsCountedByName() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            AuditLog audit = new AuditLog();
            audit.event("LOGIN_FAILURE", "email", "a@b.co");
            audit.event("LOGIN_FAILURE", "email", "c@d.co");
            audit.event("LOGIN_SUCCESS", "email", "a@b.co");
            assertThat(registry.get("vectorflow.audit.events").tag("event", "LOGIN_FAILURE").counter().count()).isEqualTo(2);
            assertThat(registry.get("vectorflow.audit.events").tag("event", "LOGIN_SUCCESS").counter().count()).isEqualTo(1);
        } finally {
            Metrics.removeRegistry(registry);
        }
    }
}
