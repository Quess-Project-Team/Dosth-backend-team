package com.dosth.backend.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/** Display-safe errors scoped to Helper-owned surfaces, including failures before MVC. */
@Component
public class HelperApiSecurity implements AuthenticationEntryPoint,AccessDeniedHandler {
    private final SecurityErrorResponseWriter writer;
    public HelperApiSecurity(ObjectMapper json){this.writer=new SecurityErrorResponseWriter(json);}
    @Override public void commence(HttpServletRequest request,HttpServletResponse response,AuthenticationException error)throws IOException{
        writer.writeUnauthorized(request,response,error);
    }
    @Override public void handle(HttpServletRequest request,HttpServletResponse response,org.springframework.security.access.AccessDeniedException error)throws IOException{
        writer.writeForbidden(request,response,"Current participant access is required");
    }
}
