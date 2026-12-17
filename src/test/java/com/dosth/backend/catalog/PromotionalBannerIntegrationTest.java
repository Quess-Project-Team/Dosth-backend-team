package com.dosth.backend.catalog;

import com.dosth.backend.promotions.*;
import com.dosth.backend.catalog.media.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.http.MediaType;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PromotionalBannerIntegrationTest extends CatalogApiTestSupport {
 @Autowired BannerService banners;@Autowired BannerMediaService media;@Autowired CatalogOrphanReconciler reconciler;@Value("${catalog.storage.root}") String storage;
 private UUID banner(String title,boolean active,int order) throws Exception{return UUID.fromString(banners.save(admin,null,json.readTree("{\"title\":\""+title+"\",\"placement\":\"CUSTOMER_HOME\",\"active\":"+active+",\"displayOrder\":"+order+"}")).path("id").asText());}
 private MockMultipartFile png(int color) throws Exception{var image=new BufferedImage(3,3,BufferedImage.TYPE_INT_RGB);image.setRGB(0,0,color);var bytes=new ByteArrayOutputStream();ImageIO.write(image,"png",bytes);return new MockMultipartFile("file","../../untrusted.png","image/png",bytes.toByteArray());}
 @Test void adminCrudPaginationAndOptimisticVersionAreEnforced() throws Exception {
  var response=api.perform(post("/api/v1/admin/promotions/banners").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Admin banner unique\",\"placement\":\"BOOKING\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.active").value(false)).andReturn();String id=json.readTree(response.getResponse().getContentAsString()).path("id").asText();
  api.perform(patch("/api/v1/admin/promotions/banners/"+id).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"active\":true}")).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
  api.perform(patch("/api/v1/admin/promotions/banners/"+id).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0,\"title\":\"stale\"}")).andExpect(status().isConflict());
  api.perform(get("/api/v1/admin/promotions/banners").header("Authorization","Bearer "+token).param("search","Admin banner unique").param("placement","BOOKING").param("active","true")).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
  api.perform(get("/api/v1/admin/promotions/banners").header("Authorization","Bearer "+token).param("sort","id;delete")).andExpect(status().isBadRequest());
 }
 @Test void anonymousAndCustomerCannotMutateOrPreview() throws Exception {
  UUID id=banner("Protected",false,0);
  api.perform(post("/api/v1/admin/promotions/banners").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
  api.perform(patch("/api/v1/admin/promotions/banners/"+id).header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
  api.perform(get("/api/v1/admin/promotions/banners/"+id+"/image").header("Authorization","Bearer "+customerToken())).andExpect(status().isForbidden());
 }
 @Test void publicDeliveryFiltersWindowsAndInactiveNavigationTargets() throws Exception {
  UUID active=banner("Visible synthetic",true,2),future=banner("Future synthetic",true,0),expired=banner("Expired synthetic",true,0),target=banner("Hidden target synthetic",true,0);banner("Inactive synthetic",false,0);
  db.update("UPDATE promotional_banners SET starts_at=now()+interval '1 day' WHERE id=?",future);db.update("UPDATE promotional_banners SET ends_at=now()-interval '1 second' WHERE id=?",expired);long category=category(false);db.update("UPDATE promotional_banners SET action_type='CATEGORY',category_id=? WHERE id=?",category,target);
  var result=api.perform(get("/api/v1/promotions/banners").param("placement","CUSTOMER_HOME")).andExpect(status().isOk()).andReturn();var array=json.readTree(result.getResponse().getContentAsString());var ids=new HashSet<String>();array.forEach(n->ids.add(n.path("id").asText()));assertThat(ids).contains(active.toString()).doesNotContain(future.toString(),expired.toString(),target.toString());
  api.perform(get("/api/v1/promotions/banners").param("placement","UNKNOWN")).andExpect(status().isBadRequest());
 }
 @Test void mediaPreviewVersioningConditionalRequestsAndRevocation() throws Exception {
  UUID id=banner("Media synthetic",false,0);var upload=api.perform(multipart("/api/v1/admin/promotions/banners/"+id+"/image").file(png(0xff0000)).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn();String url=json.readTree(upload.getResponse().getContentAsString()).path("imageUrl").asText();System.out.println("R23_MOBILE_BANNER="+banners.read(id));
  api.perform(get("/api/v1/admin/promotions/banners/"+id+"/image").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));api.perform(get(url)).andExpect(status().isNotFound());
  banners.save(admin,id,json.readTree("{\"expectedVersion\":1,\"active\":true}"));var first=api.perform(get(url)).andExpect(status().isOk()).andExpect(header().string("X-Content-Type-Options","nosniff")).andReturn();String etag=first.getResponse().getHeader("ETag");
  api.perform(head(url)).andExpect(status().isOk()).andExpect(content().bytes(new byte[0]));api.perform(get(url).header("If-None-Match",etag)).andExpect(status().isNotModified());
  db.update("UPDATE promotional_banners SET active=false WHERE id=?",id);api.perform(get(url).header("If-None-Match",etag)).andExpect(status().isNotFound());
 }
 @Test void replacementRemovalAndOrphanRecoveryPreserveCurrentReferences() throws Exception {
  UUID id=banner("Reconcile synthetic",true,0);var first=media.replace(admin,id,png(0xff0000));String old=db.queryForObject("SELECT image_object_key FROM promotional_banners WHERE id=?",String.class,id);var current=media.replace(admin,id,png(0x00ff00));String key=db.queryForObject("SELECT image_object_key FROM promotional_banners WHERE id=?",String.class,id);
  Files.setLastModifiedTime(Path.of(storage,old),FileTime.from(Instant.now().minusSeconds(60)));Files.setLastModifiedTime(Path.of(storage,key),FileTime.from(Instant.now().minusSeconds(60)));reconciler.reconcile();assertThat(Files.exists(Path.of(storage,old))).isFalse();assertThat(Files.exists(Path.of(storage,key))).isTrue();api.perform(get(first.imageUrl())).andExpect(status().isNotFound());api.perform(get(current.imageUrl())).andExpect(status().isOk());
  api.perform(delete("/api/v1/admin/promotions/banners/"+id+"/image").header("Authorization","Bearer "+token)).andExpect(status().isNoContent());api.perform(get(current.imageUrl())).andExpect(status().isNotFound());
 }
 @Test void malformedImagesAndUnknownOrCrossCategoryActionsAreRejected() throws Exception {
  UUID id=banner("Invalid synthetic",false,0);api.perform(multipart("/api/v1/admin/promotions/banners/"+id+"/image").file(new MockMultipartFile("file","x.png","image/png","not-an-image".getBytes())).header("Authorization","Bearer "+token)).andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
  assertThatThrownBy(()->banners.save(admin,null,json.readTree("{\"title\":\"Bad\",\"placement\":\"BOOKING\",\"imageUrl\":\"file:///secret\"}"))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  long first=category(true),second=category(true),task=task(second,true);assertThatThrownBy(()->banners.save(admin,null,json.readTree("{\"title\":\"Bad\",\"placement\":\"BOOKING\",\"action\":{\"type\":\"SERVICE\",\"categoryId\":"+first+",\"taskId\":"+task+"}}"))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
 }
}
