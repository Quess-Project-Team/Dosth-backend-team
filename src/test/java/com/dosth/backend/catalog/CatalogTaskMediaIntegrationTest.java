package com.dosth.backend.catalog;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class CatalogTaskMediaIntegrationTest extends CatalogApiTestSupport {
 @Test void uploadReplaceAndIdempotentRemoval() throws Exception {
 long parent=category(false),id=task(parent,false); String url="/api/v1/admin/categories/"+parent+"/tasks/"+id+"/image";
 var first=api.perform(multipart(url).file(CatalogImageFixtures.image(1)).header("Authorization","Bearer "+token)).andExpect(status().isCreated()).andExpect(jsonPath("$.mediaType").value("image/png")).andReturn();
 String before=json.readTree(first.getResponse().getContentAsString()).get("imageUrl").asText();
 assertThat(first.getResponse().getContentAsString()).doesNotContain("objectKey","uploads/","private-kyc");
 var replacement=api.perform(multipart(url).file(CatalogImageFixtures.image(2)).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn();
 assertThat(json.readTree(replacement.getResponse().getContentAsString()).get("imageUrl").asText()).isNotEqualTo(before);
 api.perform(delete(url).header("Authorization","Bearer "+token)).andExpect(status().isNoContent());
 api.perform(delete(url).header("Authorization","Bearer "+token)).andExpect(status().isNoContent());
 assertThat(db.queryForObject("SELECT image_object_key FROM tasks WHERE id=?",String.class,id)).isNull();
 assertThat(db.queryForObject("SELECT active FROM tasks WHERE id=?",Boolean.class,id)).isFalse();
 }
 @Test void authorizationAndValidation() throws Exception {
 long parent=category(false),id=task(parent,false); String url="/api/v1/admin/categories/"+parent+"/tasks/"+id+"/image";
 api.perform(multipart(url).file(CatalogImageFixtures.image(1))).andExpect(status().isUnauthorized());
 api.perform(multipart(url).file(CatalogImageFixtures.image(1)).header("Authorization","Bearer "+customerToken())).andExpect(status().isForbidden());
 api.perform(multipart(url).file(new MockMultipartFile("file","a.txt","text/plain",new byte[]{1})).header("Authorization","Bearer "+token)).andExpect(status().isUnsupportedMediaType());
 api.perform(multipart(url).file(new MockMultipartFile("file","a.png","image/png",new byte[0])).header("Authorization","Bearer "+token)).andExpect(status().isBadRequest());
 api.perform(multipart(url).header("Authorization","Bearer "+token)).andExpect(status().isBadRequest());
 api.perform(delete(url).header("Authorization","Bearer "+customerToken())).andExpect(status().isForbidden());
 assertThat(db.queryForObject("SELECT image_object_key FROM tasks WHERE id=?",String.class,id)).isNull();
 }
 @Test void rejectsWrongParent() throws Exception {
 long parent=category(true),other=category(true),id=task(parent,true);
 api.perform(multipart("/api/v1/admin/categories/"+other+"/tasks/"+id+"/image").file(CatalogImageFixtures.image(1)).header("Authorization","Bearer "+token)).andExpect(status().isNotFound());
 api.perform(delete("/api/v1/admin/categories/"+other+"/tasks/"+id+"/image").header("Authorization","Bearer "+token)).andExpect(status().isNotFound());
}
}
