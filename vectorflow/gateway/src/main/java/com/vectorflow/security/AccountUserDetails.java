package com.vectorflow.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Date;

/** Spring Security user that also knows when its password last changed. */
public class AccountUserDetails extends User {

    private final LocalDateTime passwordChangedAt;

    public AccountUserDetails(String username, String password, Collection<? extends GrantedAuthority> authorities,
                              LocalDateTime passwordChangedAt) {
        super(username, password, authorities);
        this.passwordChangedAt = passwordChangedAt;
    }

    /**
     * True when a token issued at {@code issuedAt} predates the last password change.
     * JWT times have second precision, so compare whole seconds: a token issued in the
     * same second as the change (the one handed out by the change itself) stays valid.
     */
    public boolean tokenRevoked(Date issuedAt) {
        if (passwordChangedAt == null) {
            return false;
        }
        if (issuedAt == null) {
            return true;
        }
        long changed = passwordChangedAt.atZone(ZoneId.systemDefault()).toEpochSecond();
        return issuedAt.toInstant().getEpochSecond() < changed;
    }
}
