package com.dosth.backend.admin;

import com.dosth.backend.catalog.*;
import com.dosth.backend.common.exception.ApiException;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class CatalogTaskManagementIntegrationTest {
    @Autowired MockMvc api; @Autowired JdbcTemplate db; @Autowired JwtEncoder encoder; @Autowired ObjectMapper json; @Autowired AdminTaskCommandService tasks;
    @Value("${jwt.issuer}") String issuer; @Value("${jwt.audience}") String audience; @Value("${jwt.app-audience}") String appAudience;
    String token;long admin,parent;
    @BeforeEach void admin() {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        admin=AdminTestSupport.createAdminUser(db,AdminTestSupport.nextUsername(),"ACTIVE");token=AdminTestSupport.generateToken(encoder,issuer,audience,admin,"ADMIN");
        parent=db.queryForObject("INSERT INTO categories(name,active) VALUES (?,false) RETURNING id",Long.class,"Commands "+UUID.randomUUID());
    }
    @Test void creationDefaultsInactiveAndPatchPreservesOmittedFieldsAndAudits() throws Exception {
        String response=api.perform(post("/api/v1/admin/categories/"+parent+"/tasks").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"  Synthetic task  \",\"description\":\"Description\",\"displayOrder\":3}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.active").value(false)).andExpect(jsonPath("$.name").value("Synthetic task")).andReturn().getResponse().getContentAsString();
        long id=json.readTree(response).path("id").asLong();
        api.perform(patch("/api/v1/admin/categories/"+parent+"/tasks/"+id).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.description").value("Description")).andExpect(jsonPath("$.displayOrder").value(3));
        assertThat(db.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_type='tasks' AND entity_id=?",Integer.class,id)).isEqualTo(2);
    }
    @Test void duplicateCrossCategoryAndInvalidUpdatesAreControlled() throws Exception {
        var task=tasks.create(admin,parent,new AdminTaskRequests.Create("Existing",null,true,0));
        api.perform(post("/api/v1/admin/categories/"+parent+"/tasks").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Existing\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TASK_NAME_TAKEN"));
        long other=db.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"Other "+UUID.randomUUID());
        api.perform(patch("/api/v1/admin/categories/"+other+"/tasks/"+task.id()).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isNotFound());
        api.perform(patch("/api/v1/admin/categories/"+parent+"/tasks/"+task.id()).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        api.perform(patch("/api/v1/admin/categories/"+parent+"/tasks/"+task.id()).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"displayOrder\":-1}"))
                .andExpect(status().isBadRequest());
        assertThat(db.queryForObject("SELECT active FROM tasks WHERE id=?",Boolean.class,task.id())).isTrue();
    }
    @Test void concurrentDuplicateCreationCommitsOneTaskAndOneAudit() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            var requests=List.<Callable<Integer>>of(()->attempt(),()->attempt());
            var codes=new ArrayList<Integer>();for(var result:pool.invokeAll(requests))codes.add(result.get());
            assertThat(codes).containsExactlyInAnyOrder(201,409);
            assertThat(db.queryForObject("SELECT count(*) FROM tasks WHERE category_id=?",Integer.class,parent)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT count(*) FROM audit_logs WHERE action='TASK_CREATED' AND metadata->>'categoryId'=?",Integer.class,Long.toString(parent))).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }
    private int attempt() {try{tasks.create(admin,parent,new AdminTaskRequests.Create("Concurrent",null,false,0));return 201;}catch(ApiException e){return e.getStatus().value();}}
    @Test void rejectsAnonymousAndCustomerWrites() throws Exception {
        api.perform(post("/api/v1/admin/categories/"+parent+"/tasks").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Denied\"}"))
                .andExpect(status().isUnauthorized());
        String customer=AdminTestSupport.generateToken(encoder,issuer,appAudience,AdminTestSupport.createCustomerUser(db,"ACTIVE"),"CUSTOMER");
        api.perform(post("/api/v1/admin/categories/"+parent+"/tasks").header("Authorization","Bearer "+customer).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Denied\"}"))
                .andExpect(status().isForbidden());
    }
}
