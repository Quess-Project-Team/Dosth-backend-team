package com.dosth.backend.service;
import com.dosth.backend.common.exception.KycException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
@Service
public class KycActorService {
    public record Helper(long id,String phone,String accountStatus,String approvalStatus){
        @Override public String toString(){return "Helper[REDACTED]";}
    }
    private final JdbcTemplate jdbc;
    public KycActorService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public long admin(Authentication auth){
        long id=subject(auth,"ADMIN");
        var rows=jdbc.query("SELECT id FROM users WHERE id=? AND role='ADMIN' AND status='ACTIVE' FOR SHARE",
            (r,n)->r.getLong(1),id);
        if(rows.isEmpty())throw denied();return id;
    }
    public Helper helper(Authentication auth,boolean lock){
        long id=subject(auth,"HELPER");var h=target(id,lock);
        if(!"ACTIVE".equals(h.accountStatus())||"SUSPENDED".equals(h.approvalStatus()))throw denied();
        return h;
    }
    public Helper target(long id,boolean lock){
        if(id<=0)throw KycException.invalid(java.util.Map.of("helper_id","A positive helper ID is required"));
        var rows=jdbc.query("""
            SELECT u.id,u.phone,u.status::text,h.approval_status::text
            FROM helper_profiles h JOIN users u ON u.id=h.user_id
            WHERE h.user_id=? AND u.role='HELPER'
            """+(lock?" FOR UPDATE OF h,u":""),(r,n)->new Helper(r.getLong(1),r.getString(2),r.getString(3),r.getString(4)),id);
        if(rows.isEmpty())throw new KycException(HttpStatus.NOT_FOUND,"Helper profile is unavailable");
        return rows.getFirst();
    }
    private long subject(Authentication auth,String role){
        if(!(auth instanceof JwtAuthenticationToken token)||!auth.isAuthenticated())throw new KycException(HttpStatus.UNAUTHORIZED,"An access token is required");
        boolean allowed=auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_"+role));
        boolean admin=auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_ADMIN"));
        if(!allowed||("HELPER".equals(role)&&admin))throw denied();
        try{long id=Long.parseLong(token.getToken().getSubject());if(id>0)return id;}catch(Exception ignored){}
        throw denied();
    }
    private KycException denied(){return new KycException(HttpStatus.FORBIDDEN,"Current active account and required role are necessary");}
}
