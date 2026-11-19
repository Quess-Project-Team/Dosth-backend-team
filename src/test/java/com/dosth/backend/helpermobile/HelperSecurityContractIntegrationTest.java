package com.dosth.backend.helpermobile;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HelperSecurityContractIntegrationTest extends HelperReadModelTestSupport {
    @Test void authenticationErrorsHaveSafeCodesTraceHeadersAndExpiryDistinction()throws Exception{
        long h=helper();
        mvc.perform(get("/api/v1/helpers/me/dashboard")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
            .andExpect(header().exists("X-Request-ID")).andExpect(header().exists("X-Server-Time"));
        String expired=encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(Long.toString(h))
            .issuedAt(Instant.now().minusSeconds(900)).expiresAt(Instant.now().minusSeconds(120)).claim("roles",List.of("HELPER")).claim("token_type","access").build())).getTokenValue();
        mvc.perform(get("/api/v1/helpers/me/dashboard").header("Authorization","Bearer "+expired)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        mvc.perform(get("/api/v1/helpers/me/earnings").header("Authorization","Bearer malformed")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }
    @Test void restrictedHelperCannotReadBillsOrLedgerButCanonicalCustomerBillAccessIsPreserved()throws Exception{
        long h=helper(),b=booking(h,"ASSIGNED");
        long customer=jdbc.queryForObject("SELECT customer_id FROM bookings WHERE id=?",Long.class,b);
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",h);
        mvc.perform(as(get("/api/v1/bookings/"+b+"/bill"),h,"HELPER")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(as(get("/api/v1/helpers/me/earnings"),h,"HELPER")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HELPER_ACCOUNT_SUSPENDED"));
        mvc.perform(as(get("/api/v1/bookings/"+b+"/bill"),customer,"CUSTOMER")).andExpect(status().isOk());
    }
}
