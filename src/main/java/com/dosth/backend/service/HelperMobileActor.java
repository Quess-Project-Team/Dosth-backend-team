package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ApiFieldError;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

@Service
public class HelperMobileActor {
    private final JdbcTemplate jdbc;

    public HelperMobileActor(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private enum LockMode {
        NONE(""),
        SHARE(" FOR SHARE OF h,u"),
        UPDATE(" FOR UPDATE OF h,u"),
        NO_KEY_UPDATE(" FOR NO KEY UPDATE OF h,u");

        private final String clause;

        LockMode(String clause) {
            this.clause = clause;
        }
    }

    /** Caller owns a transaction. Locks coordinate with existing Admin/KYC account changes. */
    public long requireHelper(Authentication auth, boolean write) {
        return requireHelper(auth, false, write ? LockMode.UPDATE : LockMode.SHARE);
    }

    /** Non-locking helper verification for read-only transactions such as profile picture delivery. */
    public long requireHelperReadOnly(Authentication auth) {
        return requireHelper(auth, false, LockMode.NONE);
    }

    /** Operational access is distinct from profile, onboarding and explicit booking cleanup access. */
    public long requireOperationalHelper(Authentication auth, boolean write) {
        return requireHelper(auth, true, write ? LockMode.UPDATE : LockMode.SHARE);
    }

    /** Read-only operational checks must not request row locks from PostgreSQL. */
    public long requireOperationalHelperReadOnly(Authentication auth) {
        return requireHelper(auth, true, LockMode.NONE);
    }

    /** Serialize starts and account changes without blocking cancellation's foreign-key checks. */
    public long requireOperationalHelperForServiceStart(Authentication auth) {
        return requireHelper(auth, true, LockMode.NO_KEY_UPDATE);
    }

    private long requireHelper(Authentication auth, boolean operational, LockMode lockMode) {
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
                """ + lockMode.clause,
                (r, n) -> new String[]{r.getString(1), r.getString(2)}, id);
        if (states.isEmpty()) throw denied();
        var state=states.getFirst();
        if (!"ACTIVE".equals(state[0]) || "SUSPENDED".equals(state[1])) {
            String code="DEACTIVATED".equals(state[0])?"HELPER_ACCOUNT_DEACTIVATED":
                    "SUSPENDED".equals(state[0])||"SUSPENDED".equals(state[1])?"HELPER_ACCOUNT_SUSPENDED":"HELPER_ACCOUNT_RESTRICTED";
            throw new ApiException(HttpStatus.FORBIDDEN,code,"Your Helper account is restricted",
                    List.of(new ApiFieldError("account_status",state[0]),new ApiFieldError("approval_status",state[1])));
        }
        if (operational && !"APPROVED".equals(state[1])) {
            throw new ApiException(HttpStatus.FORBIDDEN, "HELPER_NOT_ELIGIBLE",
                    "An approved Helper account is required for operational access",
                    List.of(new ApiFieldError("approval_status", state[1])));
        }
        return id;
    }

    private ApiException denied() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "A current active Helper account is required");
    }
}
