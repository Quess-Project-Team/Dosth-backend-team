package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class ServiceConfigurationManagementIntegrationTest extends CatalogApiTestSupport {
 @Autowired ServiceConfigurationManagement service;
 private ServiceConfigurationManagement.Draft draft(long version) throws Exception{return new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":100,\"fields\":[]}"),true,false,null,null,version);}
 @Test void publishesPreservesHistoryAndRejectsStaleUpdates() throws Exception{
  long c=category(true),t=task(c,true);service.draft(admin,c,t,draft(0));
  long id=db.queryForObject("SELECT id FROM service_configurations WHERE task_id=?",Long.class,t),revision=db.queryForObject("SELECT id FROM service_configuration_revisions WHERE configuration_id=?",Long.class,id);
  assertThatThrownBy(()->service.update(admin,c,t,revision,draft(0))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  service.update(admin,c,t,revision,draft(1));service.publish(admin,c,t,revision,2);
  assertThat(db.queryForObject("SELECT active FROM service_configurations WHERE id=?",Boolean.class,id)).isTrue();
  assertThatThrownBy(()->service.update(admin,c,t,revision,draft(3))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  service.draft(admin,c,t,draft(3));service.deactivate(admin,c,t,4);
  assertThat(db.queryForObject("SELECT count(*) FROM service_configuration_revisions WHERE configuration_id=?",Integer.class,id)).isEqualTo(2);
  assertThat(db.queryForObject("SELECT state FROM service_configuration_revisions WHERE id=?",String.class,revision)).isEqualTo("PUBLISHED");
 }
 @Test void invalidDraftDoesNotPersistAndCrossCategoryRejected() throws Exception{
  long c=category(true),t=task(c,true),other=category(true);
  assertThatThrownBy(()->service.draft(admin,other,t,draft(0))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  var invalid=new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":-1,\"fields\":[]}"),true,false,null,null,0);
  assertThatThrownBy(()->service.draft(admin,c,t,invalid)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  assertThat(db.queryForObject("SELECT count(*) FROM service_configurations WHERE task_id=?",Integer.class,t)).isZero();
 }
 @Test void existingAdminSecurityGuardsApply() throws Exception{
  api.perform(get("/api/v1/admin/service-configurations")).andExpect(status().isUnauthorized());
  api.perform(get("/api/v1/admin/service-configurations").header("Authorization","Bearer "+customerToken())).andExpect(status().isForbidden());
  api.perform(get("/api/v1/admin/service-configurations").header("Authorization","Bearer "+token)).andExpect(status().isOk());
 }
 @Test void paginationFiltersAndSortAreBoundedAndDeterministic() throws Exception{
  long c=category(true),first=task(c,true),second=task(c,true);service.draft(admin,c,first,draft(0));service.draft(admin,c,second,draft(0));
  api.perform(get("/api/v1/admin/service-configurations").header("Authorization","Bearer "+token).param("categoryId",Long.toString(c)).param("published","false").param("active","false").param("size","1").param("page","1").param("sort","taskId,asc")).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.totalPages").value(2)).andExpect(jsonPath("$.content[0].task_id").value(second));
  api.perform(get("/api/v1/admin/service-configurations").header("Authorization","Bearer "+token).param("sort","id;delete")).andExpect(status().isBadRequest());
  api.perform(get("/api/v1/admin/service-configurations").header("Authorization","Bearer "+token).param("size","101")).andExpect(status().isBadRequest());
 }
 @Test void expiredPublicationDoesNotMutateDraftOrEnableConfiguration() throws Exception{
  long c=category(true),t=task(c,true);var original=draft(0);service.draft(admin,c,t,new ServiceConfigurationManagement.Draft(original.pricingModel(),original.definition(),true,false,java.time.Instant.now().minusSeconds(120),java.time.Instant.now().minusSeconds(60),0));long revision=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);
  assertThatThrownBy(()->service.publish(admin,c,t,revision,1)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class).hasMessageContaining("Expired");assertThat(db.queryForObject("SELECT state FROM service_configuration_revisions WHERE id=?",String.class,revision)).isEqualTo("DRAFT");assertThat(db.queryForObject("SELECT active FROM service_configurations WHERE task_id=?",Boolean.class,t)).isFalse();
 }
 @Test void extremeNumericConstraintsAndReservedIdentifiersAreRejected() throws Exception{
  long c=category(true),t=task(c,true);
  for(String definition:new String[]{"{\"currency\":\"INR\",\"fields\":[],\"duration\":{\"minimum\":0,\"maximum\":1e100000,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}}","{\"currency\":\"INR\",\"fields\":[{\"id\":\"constructor\",\"label\":\"Unsafe\",\"type\":\"TEXT\",\"required\":false}],\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}}"})assertThatThrownBy(()->service.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree(definition),true,false,null,null,0))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
 }
}
