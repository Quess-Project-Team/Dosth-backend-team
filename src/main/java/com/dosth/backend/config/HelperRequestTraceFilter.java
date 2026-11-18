package com.dosth.backend.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE+20)
public class HelperRequestTraceFilter extends OncePerRequestFilter {
    private final HelperWorkflowProperties workflows;
    public HelperRequestTraceFilter(HelperWorkflowProperties workflows){this.workflows=workflows;}
    @Override protected boolean shouldNotFilter(HttpServletRequest request){
        String p=request.getRequestURI();
        return !(p.startsWith("/api/v1/helpers/")&&!p.contains("/kyc")||p.matches("/api/v1/bookings/[0-9]+/bill")
            ||workflows.enabled()&&(p.equals("/api/v1/bookings")||p.startsWith("/api/v1/bookings/")||p.startsWith("/api/v1/me/devices/")));
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
        String previous=MDC.get("helperRequestId");String id=UUID.randomUUID().toString();
        response.setHeader("X-Request-ID",id);response.setHeader("X-Server-Time",Instant.now().toString());response.setHeader("Cache-Control","no-store");MDC.put("helperRequestId",id);
        try{chain.doFilter(request,response);}finally{if(previous==null)MDC.remove("helperRequestId");else MDC.put("helperRequestId",previous);}
    }
}
