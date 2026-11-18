package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

@Service
public class HelperMobileActor {
    private final JdbcTemplate jdbc;

    public HelperMobileActor(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Caller owns a transaction. Locks coordinate with existing Admin/KYC account changes. */
    public long requireHelper(Authentication auth, boolean write) {
        if (!(auth instanceof JwtAuthenticationToken token) || !auth.isAuthenticated()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "An access token is required");
        }
        boolean helper = auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_HELPER"));
        boolean otherRole = auth.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_CUSTOMER"));
        if (!helper || otherRole) throw denied();
        final long id;
        try {
            id = Long.parseLong(token.getToken().getSubject());
            if (id <= 0) throw new NumberFormatException();
        } catch (RuntimeException e) { throw denied(); }
        var states = jdbc.query("""
                SELECT u.status::text,h.approval_status::text
                FROM helper_profiles h JOIN users u ON u.id=h.user_id
                WHERE u.id=? AND u.role='HELPER'
                """ + (write ? " FOR UPDATE OF h,u" : " FOR SHARE OF h,u"),
                (r, n) -> new String[]{r.getString(1), r.getString(2)}, id);
        if (states.isEmpty() || !"ACTIVE".equals(states.getFirst()[0])
                || "SUSPENDED".equals(states.getFirst()[1])) throw denied();
        return id;
    }

    private ApiException denied() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "A current active Helper account is required");
    }
}
