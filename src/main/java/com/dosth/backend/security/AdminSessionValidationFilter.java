package com.dosth.backend.security;

import com.dosth.backend.config.SecurityErrorResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Per-request session check for authenticated admin bearer tokens.
 *
 * <p>Validates active account status, non-deleted credentials, matching token_version ("tv"),
 * and forced password change restriction using a single indexed lookup.
 */
public class AdminSessionValidationFilter extends OncePerRequestFilter {

    private static final Set<String> PERMIT_ALL_ADMIN_AUTH_PATHS = Set.of(
            "/api/v1/admin/auth/login",
            "/api/v1/admin/auth/totp/verify",
            "/api/v1/admin/auth/totp/enroll",
            "/api/v1/admin/auth/totp/enroll/verify",
            "/api/v1/admin/auth/refresh",
            "/api/v1/admin/auth/logout",
            "/api/v1/admin/auth/recovery/verify"
    );

    private static final String SESSION_QUERY = """
            SELECT u.status::text AS user_status,
                   ac.deleted_at,
                   COALESCE(ac.token_version, 0) AS token_version,
                   COALESCE(ac.must_change_password, FALSE) AS must_change_password
            FROM users u
            LEFT JOIN admin_credentials ac ON ac.user_id = u.id
            WHERE u.id = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final SecurityErrorResponseWriter errorWriter;
    private final String adminAudience;

    public AdminSessionValidationFilter(
            JdbcTemplate jdbcTemplate,
            SecurityErrorResponseWriter errorWriter,
            String adminAudience
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.errorWriter = errorWriter;
        this.adminAudience = adminAudience;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (jdbcTemplate == null) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = normalizePath(request);
        if (PERMIT_ALL_ADMIN_AUTH_PATHS.contains(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwtAuth) || !auth.isAuthenticated()) {
            filterChain.doFilter(request, response);
            return;
        }

        Jwt jwt = jwtAuth.getToken();
        if (!isAdminToken(auth)) {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId = parsePositiveUserId(jwt.getSubject());
        if (userId == null) {
            filterChain.doFilter(request, response);
            return;
        }

        AdminSessionState state = loadSessionState(userId);
        if (state == null) {
            filterChain.doFilter(request, response);
            return;
        }

        if (!"ACTIVE".equalsIgnoreCase(state.userStatus()) || state.deleted()) {
            SecurityContextHolder.clearContext();
            errorWriter.write(
                    request,
                    response,
                    HttpServletResponse.SC_UNAUTHORIZED,
                    "ACCOUNT_INACTIVE",
                    "Admin account is not active"
            );
            return;
        }

        Long tokenVersion = parseTokenVersionClaim(jwt.getClaims().get("tv"));
        if (tokenVersion == null || tokenVersion.longValue() != state.tokenVersion()) {
            SecurityContextHolder.clearContext();
            errorWriter.write(
                    request,
                    response,
                    HttpServletResponse.SC_UNAUTHORIZED,
                    "TOKEN_REVOKED",
                    "Admin session has been revoked"
            );
            return;
        }

        if (state.mustChangePassword() && !isAllowedDuringPasswordChange(request.getMethod(), path)) {
            errorWriter.write(
                    request,
                    response,
                    HttpServletResponse.SC_FORBIDDEN,
                    "PASSWORD_CHANGE_REQUIRED",
                    "Password change is required before accessing this resource"
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    private boolean isAdminToken(Authentication auth) {
        return auth.getAuthorities().stream()
                .anyMatch(granted -> "ROLE_ADMIN".equals(granted.getAuthority()));
    }

    private Long parsePositiveUserId(String subject) {
        if (subject == null || subject.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(subject.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private Long parseTokenVersionClaim(Object tvClaim) {
        if (tvClaim == null) {
            return 0L;
        }
        if (tvClaim instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private AdminSessionState loadSessionState(Long userId) {
        return jdbcTemplate.query(SESSION_QUERY, rs -> {
            if (!rs.next()) {
                return null;
            }
            String userStatus = rs.getString("user_status");
            Timestamp deletedAt = rs.getTimestamp("deleted_at");
            long tokenVersion = rs.getLong("token_version");
            boolean mustChangePassword = rs.getBoolean("must_change_password");
            return new AdminSessionState(
                    userStatus,
                    deletedAt != null,
                    tokenVersion,
                    mustChangePassword
            );
        }, userId);
    }

    private boolean isAllowedDuringPasswordChange(String method, String path) {
        if ("GET".equalsIgnoreCase(method) && "/api/v1/admin/auth/me".equals(path)) {
            return true;
        }
        if ("POST".equalsIgnoreCase(method) && "/api/v1/admin/auth/change-password".equals(path)) {
            return true;
        }
        return "POST".equalsIgnoreCase(method) && "/api/v1/admin/auth/logout".equals(path);
    }

    private String normalizePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private record AdminSessionState(
            String userStatus,
            boolean deleted,
            long tokenVersion,
            boolean mustChangePassword
    ) {
    }
}
