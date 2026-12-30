package com.dosth.backend.catalog;

import com.dosth.backend.admin.AdminTestSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.web.servlet.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest @AutoConfigureMockMvc(print=MockMvcPrint.NONE)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
public abstract class CatalogApiTestSupport {
    private static final String SCHEMA="catalog_api_"+UUID.randomUUID().toString().replace("-","");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))throw new IllegalStateException("Isolated catalog test database required");
        r.add("spring.datasource.url",()->url+"?currentSchema="+SCHEMA+",public");r.add("spring.flyway.schemas",()->SCHEMA);r.add("spring.flyway.default-schema",()->SCHEMA);
        r.add("spring.flyway.init-sqls",()->java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        r.add("catalog.storage.root",()->Path.of("target",SCHEMA,"catalog").toAbsolutePath().toString());
        r.add("kyc.storage.root",()->Path.of("target",SCHEMA,"kyc").toAbsolutePath().toString());
        r.add("profile.storage.root",()->Path.of("target",SCHEMA,"profile-pictures").toAbsolutePath().toString());
        r.add("catalog.storage.reconciliation-enabled",()->false);r.add("catalog.storage.orphan-min-age",()->"1s");
    }
    @Autowired protected JdbcTemplate db; @Autowired protected MockMvc api; @Autowired protected ObjectMapper json; @Autowired protected JwtEncoder encoder;
    @Value("${jwt.issuer}") protected String issuer; @Value("${jwt.audience}") protected String audience; @Value("${jwt.app-audience}") protected String appAudience;
    protected long admin;protected String token;
    @BeforeEach void catalogAdmin(){
        assertThat(db.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        assertThat(db.queryForObject("SELECT current_schema()",String.class)).startsWith("catalog_api_");
        admin=AdminTestSupport.createAdminUser(db,AdminTestSupport.nextUsername(),"ACTIVE");
        token=AdminTestSupport.generateToken(encoder,issuer,audience,admin,"ADMIN");
    }
    protected long category(boolean active){return db.queryForObject("INSERT INTO categories(name,active) VALUES (?,?) RETURNING id",Long.class,"Media "+UUID.randomUUID(),active);}
    protected long task(long category,boolean active){return db.queryForObject("INSERT INTO tasks(category_id,name,active) VALUES (?,?,?) RETURNING id",Long.class,category,"Task "+UUID.randomUUID(),active);}
    protected String customerToken(){return AdminTestSupport.generateToken(encoder,issuer,appAudience,AdminTestSupport.createCustomerUser(db,"ACTIVE"),"CUSTOMER");}
}
