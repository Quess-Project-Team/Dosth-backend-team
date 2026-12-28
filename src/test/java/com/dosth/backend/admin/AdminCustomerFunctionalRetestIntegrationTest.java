package com.dosth.backend.admin;

import com.dosth.backend.kyc.KycFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Committed HTTP/service transactions against synthetic fixtures only; never joins an outer test transaction. */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class AdminCustomerFunctionalRetestIntegrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry){
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+"))
            throw new IllegalStateException("A dedicated Helper test database is required");
        registry.add("spring.datasource.url",()->url);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtEncoder encoder;
    @Autowired PasswordEncoder passwords;
    @Autowired StringRedisTemplate redis;
    @Value("${jwt.issuer}") String issuer;
    @Value("${jwt.audience}") String audience;
    private final Set<Long> createdUsers=new LinkedHashSet<>();
    private final Set<String> createdRedisKeys=new HashSet<>();
    private boolean isolatedDatabase;
    private record Fixture(long customer,long admin,String token,String initialEmail){}

    @BeforeEach void guard(){
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        isolatedDatabase=true;
    }
    @AfterEach void cleanup(){
        if(!isolatedDatabase)return;
        if(!createdRedisKeys.isEmpty())redis.delete(createdRedisKeys);
        for(long id:createdUsers){
            jdbc.update("DELETE FROM audit_logs WHERE actor_user_id=? OR (entity_type='users' AND entity_id=?)",id,id);
            jdbc.update("DELETE FROM refresh_tokens WHERE user_id=?",id);
            jdbc.update("DELETE FROM user_credentials WHERE user_id=?",id);
            jdbc.update("DELETE FROM customer_profiles WHERE user_id=?",id);
            jdbc.update("DELETE FROM users WHERE id=?",id);
        }
    }

    @Test void bug031CommitsIndividualAndCombinedFieldsAndAuditBeforeSubsequentGet()throws Exception{
        var f=fixture();
        update(f,Map.of("fullName","  Updated Customer Name  "));
        expectGet(f,"Updated Customer Name",f.initialEmail(),null);
        assertThat(audits(f,"ADMIN_CUSTOMER_PROFILE_UPDATED")).isEqualTo(1);

        String email="updated-"+f.customer()+"@example.invalid";
        update(f,Map.of("email","  "+email.toUpperCase(Locale.ROOT)+"  "));
        expectGet(f,"Updated Customer Name",email,null);
        assertThat(audits(f,"ADMIN_CUSTOMER_PROFILE_UPDATED")).isEqualTo(2);

        String phone="+91"+(9_000_000_000L+f.customer()%100_000_000L);
        update(f,Map.of("phone",phone));
        expectGet(f,"Updated Customer Name",email,phone);
        assertThat(audits(f,"ADMIN_CUSTOMER_PROFILE_UPDATED")).isEqualTo(3);

        String finalEmail="final-"+f.customer()+"@example.invalid";
        String finalPhone="+91"+(8_000_000_000L+f.customer()%100_000_000L);
        update(f,Map.of("fullName","Final Customer Name","email",finalEmail,"phone",finalPhone));
        expectGet(f,"Final Customer Name",finalEmail,finalPhone);
        assertThat(jdbc.queryForObject("SELECT full_name FROM customer_profiles WHERE user_id=?",String.class,f.customer())).isEqualTo("Final Customer Name");
        assertThat(jdbc.queryForObject("SELECT email FROM customer_profiles WHERE user_id=?",String.class,f.customer())).isEqualTo(finalEmail);
        assertThat(jdbc.queryForObject("SELECT phone FROM users WHERE id=?",String.class,f.customer())).isEqualTo(finalPhone);
        assertThat(jdbc.queryForObject("SELECT role::text||':'||status::text FROM users WHERE id=?",String.class,f.customer())).isEqualTo("CUSTOMER:ACTIVE");
        assertThat(audits(f,"ADMIN_CUSTOMER_PROFILE_UPDATED")).isEqualTo(4);

        for(var invalid:List.of(Map.of("fullName"," "),Map.of("email","invalid"),Map.of("phone","abc"))){
            mvc.perform(patch("/api/v1/admin/customers/{id}",f.customer()).header("Authorization","Bearer "+f.token())
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(invalid)))
                .andExpect(status().isBadRequest());
        }
        expectGet(f,"Final Customer Name",finalEmail,finalPhone);
        assertThat(audits(f,"ADMIN_CUSTOMER_PROFILE_UPDATED")).isEqualTo(4);
        System.out.println("CUSTOMER_RETEST Bug_031 name/email/phone/combined=200 committed_get=200 invalid=400 audits=4");
    }

    @Test void bug036DirectBlockIsCommittedIdempotentAndRestrictsLoginAndRefreshUntilUnblocked()throws Exception{
        var f=fixture();
        String username="verify_"+UUID.randomUUID().toString().replace("-","").substring(0,18);
        String password="Synthetic-"+UUID.randomUUID()+"aA1!";
        jdbc.update("INSERT INTO user_credentials(user_id,username,password_hash) VALUES (?,?,?)",f.customer(),username,passwords.encode(password));
        String ip="198.51.100."+(1+f.customer()%253);
        String hashedIp=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(ip.getBytes(StandardCharsets.UTF_8)));
        String hashedUser=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((username+"\n"+ip).getBytes(StandardCharsets.UTF_8)));
        createdRedisKeys.add("dosth:auth-rl:customer-login:ip:"+hashedIp);
        createdRedisKeys.add("dosth:auth-rl:customer-login:user:"+hashedUser);
        createdRedisKeys.add("user-login:ip:"+ip);
        createdRedisKeys.add("user-login:user:"+hashedUser);
        byte[] login=json.writeValueAsBytes(Map.of("username",username,"password",password));
        var authenticated=mvc.perform(post("/api/v1/auth/customer/login").with(r->{r.setRemoteAddr(ip);return r;})
                .contentType(MediaType.APPLICATION_JSON).content(login)).andExpect(status().isOk()).andReturn();
        String refresh=json.readTree(authenticated.getResponse().getContentAsByteArray()).path("refreshToken").asText();
        assertThat(refresh).isNotBlank();
        assertThat(refreshCount(f)).isEqualTo(1);

        mvc.perform(patch("/api/v1/admin/customers/{id}/block",f.customer()).header("Authorization","Bearer "+f.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        assertThat(storedStatus(f)).isEqualTo("SUSPENDED");
        assertThat(audits(f,"ADMIN_CUSTOMER_STATUS_CHANGED")).isEqualTo(1);
        mvc.perform(get("/api/v1/admin/customers/{id}",f.customer()).header("Authorization","Bearer "+f.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        mvc.perform(patch("/api/v1/admin/customers/{id}/block",f.customer()).header("Authorization","Bearer "+f.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        assertThat(audits(f,"ADMIN_CUSTOMER_STATUS_CHANGED")).isEqualTo(1);

        mvc.perform(post("/api/v1/auth/customer/login").with(r->{r.setRemoteAddr(ip);return r;})
                .contentType(MediaType.APPLICATION_JSON).content(login))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_ACTIVE"));
        byte[] rotation=json.writeValueAsBytes(Map.of("refreshToken",refresh));
        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(rotation))
            .andExpect(status().isUnauthorized());
        assertThat(refreshCount(f)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id=? AND revoked_at IS NULL",Long.class,f.customer())).isEqualTo(1);

        mvc.perform(patch("/api/v1/admin/customers/{id}/unblock",f.customer()).header("Authorization","Bearer "+f.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(storedStatus(f)).isEqualTo("ACTIVE");
        assertThat(audits(f,"ADMIN_CUSTOMER_STATUS_CHANGED")).isEqualTo(2);
        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(rotation)).andExpect(status().isOk());
        assertThat(refreshCount(f)).isEqualTo(2);
        System.out.println("CUSTOMER_RETEST Bug_036 block/repeat/unblock=200 suspended_login=403 suspended_refresh=401 restored_refresh=200 audits=2");
    }

    @ParameterizedTest @ValueSource(strings={"PROFILE","BLOCK"})
    void auditFailureRollsBackCustomerMutationInItsOwnHttpTransaction(String operation)throws Exception{
        var f=fixture();
        // A nonexistent actor triggers the existing audit FK without changing schema or business logic.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE id=?",Long.class,Long.MAX_VALUE)).isZero();
        String absentActor=token(Long.MAX_VALUE);
        var request=patch("/api/v1/admin/customers/"+f.customer()+(operation.equals("BLOCK")?"/block":""))
            .header("Authorization","Bearer "+absentActor);
        if(operation.equals("PROFILE"))request.contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"Must Roll Back\"}");
        var result=mvc.perform(request).andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR")).andReturn();
        Throwable failure=result.getResolvedException();
        while(failure!=null&&!(failure instanceof SQLException))failure=failure.getCause();
        assertThat(failure).isInstanceOf(SQLException.class);
        assertThat(((SQLException)failure).getSQLState()).isEqualTo("23503");
        assertThat(storedStatus(f)).isEqualTo("ACTIVE");
        expectGet(f,"Initial Customer Name",f.initialEmail(),null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_type='users' AND entity_id=?",Long.class,f.customer())).isZero();
        System.out.println("CUSTOMER_RETEST audit_failure operation="+operation+" http=500 sqlstate=23503 rollback=true");
    }

    private Fixture fixture(){
        long customer=KycFixtures.user(jdbc,"CUSTOMER","ACTIVE");createdUsers.add(customer);
        long admin=KycFixtures.user(jdbc,"ADMIN","ACTIVE");createdUsers.add(admin);
        String email="initial-"+customer+"@example.invalid";
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,'Initial Customer Name',?)",customer,email);
        return new Fixture(customer,admin,token(admin),email);
    }
    private void update(Fixture f,Map<String,String> fields)throws Exception{
        mvc.perform(patch("/api/v1/admin/customers/{id}",f.customer()).header("Authorization","Bearer "+f.token())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(fields)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(f.customer()));
    }
    private void expectGet(Fixture f,String name,String email,String phone)throws Exception{
        var result=mvc.perform(get("/api/v1/admin/customers/{id}",f.customer()).header("Authorization","Bearer "+f.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value(name)).andExpect(jsonPath("$.email").value(email));
        if(phone!=null)result.andExpect(jsonPath("$.phone").value(phone));
    }
    private long audits(Fixture f,String action){return jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE actor_user_id=? AND entity_id=? AND entity_type='users' AND action=?",Long.class,f.admin(),f.customer(),action);}
    private long refreshCount(Fixture f){return jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id=?",Long.class,f.customer());}
    private String storedStatus(Fixture f){return jdbc.queryForObject("SELECT status::text FROM users WHERE id=?",String.class,f.customer());}
    private String token(long admin){
        var claims=JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(Long.toString(admin))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("token_type","access").claim("roles",List.of("ADMIN")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
    }
}
