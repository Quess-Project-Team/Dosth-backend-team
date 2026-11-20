package com.dosth.backend.config;

import com.dosth.backend.service.HelperRealtimeHandler;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration
@EnableWebSocket
@ConditionalOnProperty(name={"helper.workflows.enabled","helper.realtime.enabled"},havingValue="true")
public class HelperRealtimeConfiguration implements WebSocketConfigurer {
    private final HelperRealtimeHandler handler;
    public HelperRealtimeConfiguration(HelperRealtimeHandler handler){this.handler=handler;}
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry){
        // Resolve the reserved events path before REST /helpers/{id} tries to parse "events" as a Long.
        if(registry instanceof ServletWebSocketHandlerRegistry servletRegistry){servletRegistry.setOrder(-1);}
        registry.addHandler(handler,"/api/v1/helpers/events").addInterceptors(new HandshakeInterceptor(){
            public boolean beforeHandshake(ServerHttpRequest request,ServerHttpResponse response,WebSocketHandler ws,Map<String,Object> attributes){
                // Native clients send Authorization; query-string credentials are never accepted.
                if(request.getURI().getRawQuery()!=null)return false;
                return request.getPrincipal() instanceof JwtAuthenticationToken token
                    &&token.getToken().getExpiresAt()!=null&&token.getToken().getExpiresAt().isAfter(Instant.now())
                    &&token.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_HELPER"));
            }
            public void afterHandshake(ServerHttpRequest request,ServerHttpResponse response,WebSocketHandler ws,Exception error){}
        }); // Default same-origin policy; no wildcard browser origins.
    }
}
