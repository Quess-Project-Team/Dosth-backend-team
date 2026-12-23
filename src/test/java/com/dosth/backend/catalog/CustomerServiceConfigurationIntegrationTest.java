package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = {
        "dynamic.booking.pricing-approved=true"
})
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
 @Test void directAssignmentModeReturnsFallbackWhenUnpublishedAndCategoryRateExists() throws Exception{
  long c=category(true),t=task(c,true);
  db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,250.00,1.00,10.00,now()-interval '1 hour')",c);
  api.perform(get(path(c,t))).andExpect(status().isNotFound());
  api.perform(get(path(c,t)).param("assignmentMode","DIRECT"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.schemaVersion").value(1))
          .andExpect(jsonPath("$.categoryId").value(c))
          .andExpect(jsonPath("$.taskId").value(t))
          .andExpect(jsonPath("$.pricingModel").value("HOURLY"))
          .andExpect(jsonPath("$.supportsInstant").value(true))
          .andExpect(jsonPath("$.supportsScheduled").value(false))
          .andExpect(jsonPath("$.fields").isArray())
          .andExpect(jsonPath("$.duration.minimum").value(1))
          .andExpect(jsonPath("$.configurationId").doesNotExist())
          .andExpect(jsonPath("$.revisionId").doesNotExist());
 }
 @Test void directAssignmentModeDoesNotOverridePublishedInstantRestriction() throws Exception{
  long c=category(true),t=task(c,true);
  db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,250.00,1.00,10.00,now()-interval '1 hour')",c);
  service.draft(admin,c,t,new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":100,\"fields\":[]}"),false,true,null,null,0));
  long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);
  service.publish(admin,c,t,rev,1);
  api.perform(get(path(c,t)).param("assignmentMode","DIRECT"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.pricingModel").value("FIXED"))
          .andExpect(jsonPath("$.supportsInstant").value(false))
          .andExpect(jsonPath("$.supportsScheduled").value(true));
 }
}
