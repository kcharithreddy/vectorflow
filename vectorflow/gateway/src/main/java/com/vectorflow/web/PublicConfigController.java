package com.vectorflow.web;

import com.vectorflow.service.AuthService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** What the sign-in page needs to know before anyone signs in. Contains no secrets. */
@RestController
public class PublicConfigController {

    public record PublicConfig(boolean demoAccounts, boolean registration) {}

    private final AuthService authService;
    private final boolean demoAccounts;

    public PublicConfigController(AuthService authService, @Value("${app.accounts.demo:true}") boolean demoAccounts) {
        this.authService = authService;
        this.demoAccounts = demoAccounts;
    }

    @GetMapping("/api/public/config")
    public ResponseEntity<PublicConfig> config() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(1)))
                .body(new PublicConfig(demoAccounts, authService.isRegistrationOpen()));
    }
}
