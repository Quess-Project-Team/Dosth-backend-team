package com.dosth.backend.helpermobile;

import java.time.*;
import java.util.*;
import java.math.BigDecimal;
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
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
abstract class HelperReadModelTestSupport {
    private static final String SCHEMA = "helper_read_" + UUID.randomUUID().toString().replace("-", "");
    static String requireTestDatabaseUrl(String url){
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))
            throw new IllegalStateException("Dedicated Helper test database required; use scripts/test-helper-mobile.ps1");
        return url;
    }
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry){
        String url=requireTestDatabaseUrl(System.getenv("DOSTH_HELPER_MOBILE_TEST_URL"));
        // Choose the schema before Hikari/Flyway initialization. Never reuse a historical
        // test database's public migration history or reconfigure an already-started pool.
        registry.add("spring.datasource.url",()->url + "?currentSchema=" + SCHEMA + ",public");
        registry.add("spring.flyway.schemas",()->SCHEMA);
        registry.add("spring.flyway.default-schema",()->SCHEMA);
        registry.add("spring.flyway.init-sqls",()->List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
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
    protected long approvedHelper(){long id=helper();jdbc.update("UPDATE helper_profiles SET approval_status='APPROVED' WHERE user_id=?",id);return id;}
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
    protected long earning(long helper,long booking,Instant time,String currency,String gross,String commission,String fee,String tax){
        var values=List.of(new BigDecimal(gross),new BigDecimal(commission),new BigDecimal(fee),new BigDecimal(tax));
        var at=time.atOffset(ZoneOffset.UTC);
        long payment=jdbc.queryForObject("INSERT INTO payments(booking_id,gateway,amount,currency,status,paid_at,provider) VALUES (?,'MOCK',?,?,'SUCCESS',?,'mock') RETURNING id",Long.class,booking,values.get(0),currency,at);
        String[] types={"CUSTOMER_PAYMENT","PLATFORM_COMMISSION","GATEWAY_FEE","GATEWAY_FEE_TAX"};
        String[] beneficiaries={"CUSTOMER","PLATFORM","GATEWAY","GATEWAY"};
        for(int n=0;n<types.length;n++)jdbc.update("INSERT INTO ledger_entries(payment_id,booking_id,entry_type,beneficiary,amount,created_at) VALUES (?,?,?,?,?,?)",payment,booking,types[n],beneficiaries[n],values.get(n),at);
        BigDecimal net=values.get(0).subtract(values.get(1)).subtract(values.get(2)).subtract(values.get(3));
        return jdbc.queryForObject("INSERT INTO ledger_entries(payment_id,booking_id,entry_type,beneficiary,user_id,amount,created_at) VALUES (?,?,'HELPER_EARNING','HELPER',?,?,?) RETURNING id",Long.class,payment,booking,helper,net,at);
    }
}
