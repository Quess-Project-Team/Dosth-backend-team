package com.dosth.backend.kyc;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
/** Synthetic authenticated principals exist only in test sources. No production token mint route. */
public final class KycFixtures {
    private KycFixtures(){}
    public static long user(JdbcTemplate jdbc,String role,String status){
        long id=jdbc.queryForObject("INSERT INTO users(phone,role,status) VALUES (?,?::user_role,?::user_status) RETURNING id",
            Long.class,"test-"+UUID.randomUUID().toString().substring(0,12),role,status);
        if(role.equals("HELPER"))jdbc.update("INSERT INTO helper_profiles(user_id,full_name) VALUES (?,'Synthetic Display Name')",id);
        return id;
    }
    public static long category(JdbcTemplate jdbc,boolean active){
        return jdbc.queryForObject("INSERT INTO categories(name,active) VALUES (?,?) RETURNING id",Long.class,"Synthetic-"+UUID.randomUUID(),active);
    }
    public static JwtAuthenticationToken auth(long id,String role){
        Jwt jwt=Jwt.withTokenValue("test-only").header("alg","HS256").subject(Long.toString(id))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("roles",List.of(role))
            .claim("token_type","access").issuer("dosth-backend").audience(List.of("dosth-admin")).build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority("ROLE_"+role)));
    }
}
