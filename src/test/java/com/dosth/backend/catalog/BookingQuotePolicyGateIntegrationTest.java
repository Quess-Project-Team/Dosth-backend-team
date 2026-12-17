package com.dosth.backend.catalog;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.http.MediaType;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@TestPropertySource(properties="dynamic.booking.quote-policy-approved=false")
class BookingQuotePolicyGateIntegrationTest extends CatalogApiTestSupport {
 @Test void quotePolicyIsDisabledUntilApproved() throws Exception{
  long count=db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class);
  api.perform(post("/api/v1/bookings/quote").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content("{\"bookingDraft\":{}}")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("QUOTE_POLICY_UNAPPROVED"));
  assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class)).isEqualTo(count);
 }
}
