package com.dosth.backend.catalog;
import com.dosth.backend.promotions.OfferManagement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OfferManagementIntegrationTest extends CatalogApiTestSupport {
 @Autowired OfferManagement offers;
 private String body(){return "{\"title\":\"Synthetic management offer\",\"discount\":{\"type\":\"FIXED_AMOUNT\",\"amountMinor\":1000,\"currency\":\"INR\"},\"perCustomerLimit\":1,\"globalLimit\":2}";}
 @Test void immutableVersionsOptimisticUpdatesAndPagination() throws Exception {
  var result=api.perform(post("/api/v1/admin/promotions/offers").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(status().isCreated()).andExpect(jsonPath("$.active").value(false)).andExpect(jsonPath("$.version").value(1)).andReturn();UUID id=UUID.fromString(json.readTree(result.getResponse().getContentAsString()).path("id").asText());
  offers.save(admin,id,json.readTree("{\"expectedVersion\":1,\"active\":true,\"title\":\"Edited synthetic offer\"}"));assertThat(offers.read(id).path("offerVersion").asInt()).isEqualTo(2);assertThat(db.queryForObject("SELECT title FROM booking_offer_versions WHERE offer_id=? AND version=1",String.class,id)).isEqualTo("Synthetic management offer");
  api.perform(patch("/api/v1/admin/promotions/offers/"+id).header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1,\"active\":false}")).andExpect(status().isConflict());
  api.perform(get("/api/v1/admin/promotions/offers").header("Authorization","Bearer "+token).param("search","Edited synthetic offer").param("active","true")).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));api.perform(get("/api/v1/admin/promotions/offers/"+id+"/redemptions").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
 }
 @Test void invalidFinancialDefinitionsCannotBePublished() throws Exception {
  for(String invalid:new String[]{body().replace("1000","0"),body().replace("\"perCustomerLimit\":1","\"perCustomerLimit\":0"),body().replace("\"globalLimit\":2","\"globalLimit\":-1"),body().replace("\"perCustomerLimit\":1","\"financialPolicy\":{\"approved\":true}"),body().replace("\"globalLimit\":2","\"eligibilityRules\":{\"pricingModels\":[\"FAKE\"]}")})api.perform(post("/api/v1/admin/promotions/offers").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().isBadRequest());
  var percentage=json.readTree("{\"title\":\"Percentage synthetic\",\"currency\":\"INR\",\"discount\":{\"type\":\"PERCENTAGE\",\"percentage\":12.5,\"maximumDiscountMinor\":1000}}");assertThat(offers.save(admin,null,percentage).path("discount").path("percentage").decimalValue()).isEqualByComparingTo("12.5");
 }
 @Test void rolesAndUnknownIdentifiersAreProtected() throws Exception {
  api.perform(post("/api/v1/admin/promotions/offers").contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(status().isUnauthorized());api.perform(post("/api/v1/admin/promotions/offers").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(status().isForbidden());api.perform(get("/api/v1/admin/promotions/offers/"+UUID.randomUUID()).header("Authorization","Bearer "+token)).andExpect(status().isNotFound());
 }
}
