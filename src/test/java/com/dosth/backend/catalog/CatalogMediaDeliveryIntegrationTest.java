package com.dosth.backend.catalog;
import com.dosth.backend.catalog.media.CatalogMediaService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.*;
class CatalogMediaDeliveryIntegrationTest extends CatalogApiTestSupport {
 @Autowired CatalogMediaService media;
 @Test void anonymousDeliveryAndConditionalCaching() throws Exception {
  long c=category(true),t=task(c,true);
  String categoryUrl=media.replaceCategory(admin,c,CatalogImageFixtures.image(1)).image().imageUrl();
  String taskUrl=media.replaceTask(admin,c,t,CatalogImageFixtures.image(2)).image().imageUrl();
  var result=api.perform(get(categoryUrl)).andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(header().string("X-Content-Type-Options","nosniff")).andExpect(header().string("Cache-Control","public, max-age=0, must-revalidate")).andReturn();
  assertThat(result.getResponse().getContentAsByteArray()).startsWith((byte)137,(byte)80,(byte)78,(byte)71);
  String etag=result.getResponse().getHeader("ETag");
  api.perform(get(categoryUrl).header("If-None-Match","\"other\", W/"+etag)).andExpect(status().isNotModified()).andExpect(content().bytes(new byte[0]));
  api.perform(head(categoryUrl)).andExpect(status().isOk()).andExpect(content().bytes(new byte[0]));
  api.perform(get(taskUrl)).andExpect(status().isOk());
  db.update("UPDATE categories SET active=false WHERE id=?",c);
  api.perform(get(categoryUrl).header("If-None-Match",etag)).andExpect(status().isNotFound());
  api.perform(get(taskUrl)).andExpect(status().isNotFound());
 }
 @Test void replacementRemovalAndInactiveResources() throws Exception {
  long c=category(true),t=task(c,false);
  String old=media.replaceCategory(admin,c,CatalogImageFixtures.image(1)).image().imageUrl();
  String current=media.replaceCategory(admin,c,CatalogImageFixtures.image(2)).image().imageUrl();
  api.perform(get(old)).andExpect(status().isNotFound());api.perform(get(current)).andExpect(status().isOk());
  String taskUrl=media.replaceTask(admin,c,t,CatalogImageFixtures.image(1)).image().imageUrl();
  api.perform(get(taskUrl)).andExpect(status().isNotFound());
  media.removeCategory(admin,c);api.perform(get(current)).andExpect(status().isNotFound());
  api.perform(get("/api/v1/catalog-media/categories/9223372036854775807/image")).andExpect(status().isNotFound());
 }
 @Test void invalidReferenceCannotExposePrivateFiles() throws Exception {
  long c=category(true);
  media.replaceCategory(admin,c,CatalogImageFixtures.image(1));
  db.update("UPDATE categories SET image_object_key='../kyc/private.png' WHERE id=?",c);
  api.perform(get("/api/v1/catalog-media/categories/"+c+"/image")).andExpect(status().isNotFound());
 }
}
