package com.dosth.backend.admin;

import com.dosth.backend.kyc.KycFixtures;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminCustomerPostgresIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtEncoder encoder;
    @Value("${jwt.issuer}") String issuer;
    @Value("${jwt.audience}") String audience;

    @Test void nativeProjectionPreservesInstantAndReturnsUtcWithoutChangingContract()throws Exception{
        long customer=KycFixtures.user(jdbc,"CUSTOMER","ACTIVE");
        long admin=KycFixtures.user(jdbc,"ADMIN","ACTIVE");
        String name="Synthetic Projection "+UUID.randomUUID();
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name) VALUES (?,?)",customer,name);
        jdbc.update("UPDATE users SET created_at=? WHERE id=?",OffsetDateTime.parse("2026-01-02T08:34:05+05:30"),customer);
        var claims=JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(Long.toString(admin))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("token_type","access")
            .claim("roles",List.of("ADMIN")).build();
        String token=encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        mvc.perform(get("/api/v1/admin/customers").param("search",name).param("status","ACTIVE")
                .param("page","0").param("size","10").param("sortBy","createdAt").param("direction","DESC")
                .header("Authorization","Bearer "+token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.content[0].id").value(customer))
            .andExpect(jsonPath("$.content[0].fullName").value(name))
            .andExpect(jsonPath("$.content[0].registeredAt").value("2026-01-02T03:04:05Z"))
            .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.page").value(0))
            .andExpect(jsonPath("$.size").value(10));
    }
}
