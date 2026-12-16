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
}
