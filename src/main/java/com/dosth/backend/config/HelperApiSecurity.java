package com.dosth.backend.config;

import com.dosth.backend.dto.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Instant;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/** Display-safe errors scoped to Helper-owned surfaces, including failures before MVC. */
@Component
public class HelperApiSecurity implements AuthenticationEntryPoint,AccessDeniedHandler {
    private final ObjectMapper json;
    public HelperApiSecurity(ObjectMapper json){this.json=json;}
    @Override public void commence(HttpServletRequest request,HttpServletResponse response,AuthenticationException error)throws IOException{
        boolean expired=false;
        for(Throwable cause=error;cause!=null;cause=cause.getCause())if(cause instanceof JwtValidationException invalid)
            expired=invalid.getErrors().stream().anyMatch(e->e.getDescription()!=null&&e.getDescription().startsWith("Jwt expired at"));
        response.setHeader("WWW-Authenticate","Bearer");
        write(request,response,401,expired?"SESSION_EXPIRED":"AUTHENTICATION_FAILED",expired?"Your session has expired":"An access token is required");
    }
    @Override public void handle(HttpServletRequest request,HttpServletResponse response,org.springframework.security.access.AccessDeniedException error)throws IOException{
        write(request,response,403,"FORBIDDEN","Current participant access is required");
    }
    private void write(HttpServletRequest request,HttpServletResponse response,int status,String code,String message)throws IOException{
        response.setStatus(status);response.setContentType("application/json");response.setHeader("Cache-Control","no-store");
        json.writeValue(response.getOutputStream(),new ApiError(Instant.now(),status,code,message,request.getRequestURI()));
    }
}
