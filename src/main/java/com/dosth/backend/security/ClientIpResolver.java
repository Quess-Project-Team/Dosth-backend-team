package com.dosth.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Resolves the client IP solely from HttpServletRequest.getRemoteAddr().
 * Spoofed X-Forwarded-For headers are ignored by default because server.forward-headers-strategy defaults to "none".
 * In reverse-proxy deployments, configure server.forward-headers-strategy=native and trusted
 * server.tomcat.remoteip.internal-proxies so Tomcat RemoteIpValve rewrites getRemoteAddr() safely.
 */
@Component
public class ClientIpResolver {

    public String resolve(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return "unknown";
        }
        return remoteAddr.trim();
    }

    public String resolveCurrent() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return resolve(servletAttributes.getRequest());
        }
        return "unknown";
    }
}
