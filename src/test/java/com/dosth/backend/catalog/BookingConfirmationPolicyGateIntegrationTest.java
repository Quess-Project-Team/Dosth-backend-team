package com.dosth.backend.catalog;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class BookingConfirmationPolicyGateIntegrationTest extends CatalogApiTestSupport {
 @Test void defaultPolicyRejectsConfirmation() throws Exception{api.perform(post("/api/v1/bookings/confirm").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content("{\"quoteId\":\"00000000-0000-0000-0000-000000000001\",\"idempotencyKey\":\"gate\"}")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("CONFIRMATION_POLICY_UNAPPROVED"));}
}
