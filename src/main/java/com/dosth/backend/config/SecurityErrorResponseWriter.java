package com.dosth.backend.config;

import com.dosth.backend.dto.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/** Reusable display-safe JSON writer for filter-chain 401 and 403 responses. */
public final class SecurityErrorResponseWriter {

    private final ObjectMapper json;

    public SecurityErrorResponseWriter(ObjectMapper json) {
        this.json = json;
    }

    public boolean isExpiredJwt(AuthenticationException error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof JwtValidationException invalid) {
                return invalid.getErrors().stream().anyMatch(
                        e -> e.getDescription() != null && e.getDescription().startsWith("Jwt expired at")
                );
            }
        }
        return false;
    }

    public void writeUnauthorized(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException error
    ) throws IOException {
        boolean expired = isExpiredJwt(error);
        response.setHeader("WWW-Authenticate", "Bearer");
        write(
                request,
                response,
                HttpServletResponse.SC_UNAUTHORIZED,
                expired ? "SESSION_EXPIRED" : "AUTHENTICATION_FAILED",
                expired ? "Your session has expired" : "An access token is required"
        );
    }

    public void writeForbidden(
            HttpServletRequest request,
            HttpServletResponse response,
            String message
    ) throws IOException {
        write(
                request,
                response,
                HttpServletResponse.SC_FORBIDDEN,
                "FORBIDDEN",
                message
        );
    }

    public void write(
            HttpServletRequest request,
            HttpServletResponse response,
            int status,
            String code,
            String message
    ) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        json.writeValue(
                response.getOutputStream(),
                new ApiError(Instant.now(), status, code, message, request.getRequestURI())
        );
    }

    public static AuthenticationEntryPoint entryPoint(SecurityErrorResponseWriter writer) {
        return writer::writeUnauthorized;
    }

    public static AccessDeniedHandler accessDeniedHandler(SecurityErrorResponseWriter writer, String forbiddenMessage) {
        return (request, response, error) -> writer.writeForbidden(request, response, forbiddenMessage);
    }
}
