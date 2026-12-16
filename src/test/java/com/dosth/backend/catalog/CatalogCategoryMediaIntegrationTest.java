package com.dosth.backend.catalog;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class CatalogCategoryMediaIntegrationTest extends CatalogApiTestSupport {
 @Test void uploadReplaceAndIdempotentRemoval() throws Exception {
 long id=category(false); String url="/api/v1/admin/categories/"+id+"/image";
 var first=api.perform(multipart(url).file(CatalogImageFixtures.image(1)).header("Authorization","Bearer "+token)).andExpect(status().isCreated()).andExpect(jsonPath("$.mediaType").value("image/png")).andReturn();
 String before=json.readTree(first.getResponse().getContentAsString()).get("imageUrl").asText();
 assertThat(first.getResponse().getContentAsString()).doesNotContain("objectKey","uploads/","private-kyc");
 var replacement=api.perform(multipart(url).file(CatalogImageFixtures.image(2)).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn();
 assertThat(json.readTree(replacement.getResponse().getContentAsString()).get("imageUrl").asText()).isNotEqualTo(before);
 api.perform(delete(url).header("Authorization","Bearer "+token)).andExpect(status().isNoContent());
 api.perform(delete(url).header("Authorization","Bearer "+token)).andExpect(status().isNoContent());
 assertThat(db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id)).isNull();
 assertThat(db.queryForObject("SELECT active FROM categories WHERE id=?",Boolean.class,id)).isFalse();
 }
 @Test void authorizationAndValidation() throws Exception {
 long id=category(false); String url="/api/v1/admin/categories/"+id+"/image";
 api.perform(multipart(url).file(CatalogImageFixtures.image(1))).andExpect(status().isUnauthorized());
 api.perform(multipart(url).file(CatalogImageFixtures.image(1)).header("Authorization","Bearer "+customerToken())).andExpect(status().isForbidden());
 api.perform(multipart(url).file(new MockMultipartFile("file","a.txt","text/plain",new byte[]{1})).header("Authorization","Bearer "+token)).andExpect(status().isUnsupportedMediaType());
 api.perform(multipart(url).file(new MockMultipartFile("file","a.png","image/png",new byte[0])).header("Authorization","Bearer "+token)).andExpect(status().isBadRequest());
 api.perform(multipart(url).header("Authorization","Bearer "+token)).andExpect(status().isBadRequest());
 api.perform(delete(url).header("Authorization","Bearer "+customerToken())).andExpect(status().isForbidden());
 assertThat(db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id)).isNull();
 }
 @Test void missingCategoryReturns404() throws Exception {
 api.perform(multipart("/api/v1/admin/categories/9223372036854775807/image").file(CatalogImageFixtures.image(1)).header("Authorization","Bearer "+token)).andExpect(status().isNotFound());
}
}
