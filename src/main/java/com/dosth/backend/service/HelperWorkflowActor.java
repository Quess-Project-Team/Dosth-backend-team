package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

@Service
public class HelperWorkflowActor {
    public record Actor(long id,String role){}
    private final JdbcTemplate jdbc;private final HelperMobileActor helpers;
    public HelperWorkflowActor(JdbcTemplate jdbc,HelperMobileActor helpers){this.jdbc=jdbc;this.helpers=helpers;}
    public Actor participant(Authentication auth,boolean write){
        return participant(auth,write,false);
    }
    public Actor operationalParticipant(Authentication auth,boolean write){
        return participant(auth,write,true);
    }
    public Actor serviceStartHelper(Authentication auth){
        if(!(auth instanceof JwtAuthenticationToken)||!auth.isAuthenticated())throw new ApiException(HttpStatus.UNAUTHORIZED,"AUTHENTICATION_FAILED","An access token is required");
        var roles=auth.getAuthorities().stream().map(a->a.getAuthority()).filter(a->a.startsWith("ROLE_")).toList();
        if(roles.size()!=1||!roles.contains("ROLE_HELPER"))throw denied();
        return new Actor(helpers.requireOperationalHelperForServiceStart(auth),"HELPER");
    }
    private Actor participant(Authentication auth,boolean write,boolean operational){
        if(!(auth instanceof JwtAuthenticationToken token)||!auth.isAuthenticated())throw new ApiException(HttpStatus.UNAUTHORIZED,"AUTHENTICATION_FAILED","An access token is required");
        var roles=auth.getAuthorities().stream().map(a->a.getAuthority()).filter(a->a.startsWith("ROLE_")).toList();
        if(roles.size()!=1)throw denied();
        if(roles.contains("ROLE_HELPER"))return new Actor(operational?helpers.requireOperationalHelper(auth,write):helpers.requireHelper(auth,write),"HELPER");
        if(!roles.contains("ROLE_CUSTOMER"))throw denied();
        final long id;try{id=Long.parseLong(token.getToken().getSubject());if(id<=0)throw new IllegalArgumentException();}catch(Exception e){throw denied();}
        var found=jdbc.query("SELECT id FROM users WHERE id=? AND role='CUSTOMER' AND status='ACTIVE' FOR SHARE",(r,n)->r.getLong(1),id);
        if(found.isEmpty())throw denied();return new Actor(id,"CUSTOMER");
    }
    public static ApiException denied(){return new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Current participant access is required");}
}
