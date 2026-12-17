package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class CustomerServiceConfigurationIntegrationTest extends CatalogApiTestSupport {
 @Autowired ServiceConfigurationManagement service;
 private String path(long c,long t){return "/api/v1/categories/"+c+"/tasks/"+t+"/form-config";}
 private long publish(long c,long t) throws Exception{
  service.draft(admin,c,t,new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":100,\"fields\":[]}"),true,false,null,null,0));
  long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);service.publish(admin,c,t,rev,1);return rev;
 }
 @Test void publicContractDoesNotExposePrivatePrices() throws Exception{
  long c=category(true),t=task(c,true);publish(c,t);
  var response=api.perform(get(path(c,t))).andExpect(status().isOk()).andExpect(jsonPath("$.schemaVersion").value(1)).andExpect(jsonPath("$.categoryId").value(c)).andExpect(jsonPath("$.taskId").value(t)).andExpect(jsonPath("$.pricingModel").value("FIXED")).andExpect(jsonPath("$.fields").isArray()).andExpect(jsonPath("$.priceMinor").doesNotExist()).andExpect(jsonPath("$.created_by").doesNotExist()).andReturn();System.out.println("R23_MOBILE_CONFIG="+response.getResponse().getContentAsString());
 }
 @Test void inactiveAndWrongParentAreUnavailable() throws Exception{
  long c=category(true),t=task(c,true),other=category(true);publish(c,t);
  api.perform(get(path(other,t))).andExpect(status().isNotFound());db.update("UPDATE categories SET active=false WHERE id=?",c);api.perform(get(path(c,t))).andExpect(status().isNotFound());
 }
 @Test void unpublishedAndDeactivatedAreUnavailable() throws Exception{
  long c=category(true),t=task(c,true);api.perform(get(path(c,t))).andExpect(status().isNotFound());publish(c,t);service.deactivate(admin,c,t,2);api.perform(get(path(c,t))).andExpect(status().isNotFound());
 }
}
