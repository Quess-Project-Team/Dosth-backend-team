package com.dosth.backend.admin;

import com.fasterxml.jackson.databind.*;
import java.util.*;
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

@SpringBootTest
@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class CatalogCategoryMetadataIntegrationTest {
    @Autowired MockMvc api; @Autowired JdbcTemplate db; @Autowired ObjectMapper json; @Autowired JwtEncoder encoder;
    @Value("${jwt.issuer}") String issuer; @Value("${jwt.audience}") String audience; @Value("${jwt.app-audience}") String appAudience;
    String token;
    @BeforeEach void admin() {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        token=AdminTestSupport.generateToken(encoder,issuer,audience,AdminTestSupport.createAdminUser(db,AdminTestSupport.nextUsername(),"ACTIVE"),"ADMIN");
    }
    private JsonNode create(String name,int order) throws Exception {
        return json.readTree(api.perform(post("/api/v1/admin/categories").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("name",name,"active",false,"displayOrder",order)))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }
    @Test void nullableImageMetadataAndOmittedPatchFieldsRemainCompatible() throws Exception {
        JsonNode created=create("Catalog "+UUID.randomUUID(),7);long id=created.path("id").asLong();
        assertThat(created.path("imageUrl").isNull()).isTrue();assertThat(created.path("displayOrder").asInt()).isEqualTo(7);
        api.perform(patch("/api/v1/admin/categories/"+id).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"description\":\"Updated\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayOrder").value(7)).andExpect(jsonPath("$.active").value(false));
        db.update("UPDATE categories SET image_object_key='categories/test.png',image_media_type='image/png',image_size_bytes=1,image_sha256=? WHERE id=?","a".repeat(64),id);
        api.perform(patch("/api/v1/admin/categories/"+id).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"displayOrder\":2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.imageUrl").value("/api/v1/catalog-media/categories/"+id+"/image?v="+"a".repeat(64)))
                .andExpect(jsonPath("$.displayOrder").value(2)).andExpect(jsonPath("$.description").value("Updated"));
    }
    @Test void defaultOrderingUsesDisplayOrderThenIdAndExplicitLegacySortStillWorks() throws Exception {
        String prefix="CatalogSort"+UUID.randomUUID().toString().replace("-","");
        long first=create(prefix+" Zed",1).path("id").asLong();long second=create(prefix+" Alpha",1).path("id").asLong();
        api.perform(get("/api/v1/admin/categories").param("q",prefix).header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(first)).andExpect(jsonPath("$.content[1].id").value(second));
        api.perform(get("/api/v1/admin/categories").param("q",prefix).param("sortBy","name").header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(second));
    }
    @Test void negativeOrderAndUnauthorizedChangesAreRejected() throws Exception {
        api.perform(post("/api/v1/admin/categories").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Invalid order\",\"displayOrder\":-1}"))
                .andExpect(status().isBadRequest());
        api.perform(get("/api/v1/admin/categories")).andExpect(status().isUnauthorized());
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        String customerToken=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");
        api.perform(get("/api/v1/admin/categories").header("Authorization","Bearer "+customerToken)).andExpect(status().isForbidden());
    }
}
