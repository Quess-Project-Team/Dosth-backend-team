package com.dosth.backend.admin;

import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class CatalogTaskDiscoveryIntegrationTest {
    @Autowired MockMvc api; @Autowired JdbcTemplate db; @Autowired JwtEncoder encoder;
    @Value("${jwt.issuer}") String issuer; @Value("${jwt.audience}") String audience; @Value("${jwt.app-audience}") String appAudience;
    String token;
    @BeforeEach void admin() {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        token=AdminTestSupport.generateToken(encoder,issuer,audience,AdminTestSupport.createAdminUser(db,AdminTestSupport.nextUsername(),"ACTIVE"),"ADMIN");
    }
    @Test void listsActiveAndInactiveTasksInAnInactiveCategoryWithStableOrderAndMetadata() throws Exception {
        long category=db.queryForObject("INSERT INTO categories(name,active) VALUES (?,false) RETURNING id",Long.class,"Discovery "+UUID.randomUUID());
        long first=db.queryForObject("INSERT INTO tasks(category_id,name,active,display_order) VALUES (?,'First inactive',false,1) RETURNING id",Long.class,category);
        long second=db.queryForObject("INSERT INTO tasks(category_id,name,active,display_order,image_object_key,image_media_type,image_size_bytes,image_sha256) VALUES (?,'Second active',true,2,'tasks/test.png','image/png',1,?) RETURNING id",Long.class,category,"b".repeat(64));
        api.perform(get("/api/v1/admin/categories/"+category+"/tasks").header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(first)).andExpect(jsonPath("$[0].active").value(false))
                .andExpect(jsonPath("$[1].id").value(second)).andExpect(jsonPath("$[1].categoryId").value(category))
                .andExpect(jsonPath("$[1].imageUrl").value("/api/v1/catalog-media/tasks/"+second+"/image?v="+"b".repeat(64)));
    }
    @Test void validatesParentAndPreservesAnEmptyListForAnExistingCategory() throws Exception {
        long category=db.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"Empty "+UUID.randomUUID());
        api.perform(get("/api/v1/admin/categories/"+category+"/tasks").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        api.perform(get("/api/v1/admin/categories/9223372036854775807/tasks").header("Authorization","Bearer "+token)).andExpect(status().isNotFound());
    }
    @Test void rejectsAnonymousAndCustomerAccess() throws Exception {
        api.perform(get("/api/v1/admin/categories/1/tasks")).andExpect(status().isUnauthorized());
        String customer=AdminTestSupport.generateToken(encoder,issuer,appAudience,AdminTestSupport.createCustomerUser(db,"ACTIVE"),"CUSTOMER");
        api.perform(get("/api/v1/admin/categories/1/tasks").header("Authorization","Bearer "+customer)).andExpect(status().isForbidden());
    }
}
