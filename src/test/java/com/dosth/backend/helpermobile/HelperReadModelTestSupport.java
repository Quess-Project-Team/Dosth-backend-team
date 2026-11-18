package com.dosth.backend.helpermobile;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
abstract class HelperReadModelTestSupport {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry){
        registry.add("spring.datasource.url",()->System.getenv("DOSTH_HELPER_MOBILE_TEST_URL"));
        registry.add("spring.data.redis.database",()->15);
        registry.add("helper.workflows.enabled",()->false);
    }
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected MockMvc mvc;
    @Autowired protected JwtEncoder encoder;
    @Value("${jwt.issuer}") protected String issuer;
    @Value("${jwt.app-audience}") protected String audience;
    @BeforeEach void guard(){assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");}
    protected long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"rm-"+UUID.randomUUID().toString().substring(0,16),role);}
    protected long helper(){long id=user("HELPER");jdbc.update("INSERT INTO helper_profiles(user_id,full_name) VALUES (?,'Synthetic Read Model Helper')",id);return id;}
    protected long booking(long helper,String status){
        long customer=user("CUSTOMER"),category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"rm-"+UUID.randomUUID());
        return jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,?,'INSTANT',?::booking_status,'Synthetic address',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,2,300,1,10,600) RETURNING id
            """,Long.class,customer,helper,category,status);
    }
    protected MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request,long id,String role){return request.header("Authorization","Bearer "+token(id,role));}
    protected String token(long id,String role){return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),JwtClaimsSet.builder()
        .issuer(issuer).audience(List.of(audience)).subject(Long.toString(id)).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
        .claim("token_type","access").claim("roles",List.of(role)).build())).getTokenValue();}
}
