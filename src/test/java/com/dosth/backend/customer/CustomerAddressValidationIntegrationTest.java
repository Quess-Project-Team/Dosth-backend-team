package com.dosth.backend.customer;

import com.dosth.backend.admin.AdminTestSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CustomerAddressValidationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EntityManager entityManager;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private String createCustomerToken() {
        long customerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        return AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, customerId, "CUSTOMER");
    }

    private byte[] addressPayload(String city, String postalCode) throws Exception {
        return objectMapper.writeValueAsBytes(Map.of(
                "label", "HOME",
                "addressLine1", "123 MG Road",
                "city", city,
                "postalCode", postalCode,
                "latitude", 12.9716,
                "longitude", 77.5946,
                "isDefault", false
        ));
    }

    @Test
    void postAddressRejectsInvalidCitiesAndAcceptsNormalizedValidCities() throws Exception {
        String token = createCustomerToken();

        for (String invalidCity : List.of("123456", "12345", "A1", "@#$%", "B")) {
            mockMvc.perform(post("/api/v1/me/addresses")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(addressPayload(invalidCity, "560001")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.message").value("Request validation failed"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("city"))
                    .andExpect(jsonPath("$.fieldErrors[0].message").value("Invalid city name"));
        }

        for (String validCity : List.of("Bengaluru", "Navi Mumbai", "St. John's", "Dehradun-Doon", "பெங்களூர்")) {
            mockMvc.perform(post("/api/v1/me/addresses")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(addressPayload(validCity, "560001")))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.city").value(validCity));
        }

        MvcResult trimmedResult = mockMvc.perform(post("/api/v1/me/addresses")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(addressPayload(" Bengaluru ", "560001")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.city").value("Bengaluru"))
                .andReturn();

        long savedId = objectMapper.readTree(trimmedResult.getResponse().getContentAsByteArray()).get("id").asLong();
        String storedCity = jdbcTemplate.queryForObject("SELECT city FROM customer_addresses WHERE id = ?", String.class, savedId);
        assertThat(storedCity).isEqualTo("Bengaluru");
    }

    @Test
    void postAddressRejectsInvalidPostalCodesAndNormalizesValidPostalCodes() throws Exception {
        String token = createCustomerToken();

        for (String invalidPostal : List.of("6000537", "ABCDEF", "56001", "060001", "5600a1", "111111", "123456", "912345")) {
            mockMvc.perform(post("/api/v1/me/addresses")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(addressPayload("Bengaluru", invalidPostal)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.message").value("Request validation failed"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("postalCode"))
                    .andExpect(jsonPath("$.fieldErrors[0].message").value("Invalid 6-digit Indian postal code"));
        }

        for (String validPostal : List.of("560001", " 560001 ", "560 001")) {
            MvcResult res = mockMvc.perform(post("/api/v1/me/addresses")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(addressPayload("Bengaluru", validPostal)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.postalCode").value("560001"))
                    .andReturn();

            long savedId = objectMapper.readTree(res.getResponse().getContentAsByteArray()).get("id").asLong();
            String storedPostal = jdbcTemplate.queryForObject(
                    "SELECT postal_code FROM customer_addresses WHERE id = ?", String.class, savedId);
            assertThat(storedPostal).isEqualTo("560001");
        }
    }

    @Test
    void postAddressReturnsBothFieldErrorsWhenCityAndPostalCodeAreBothInvalid() throws Exception {
        String token = createCustomerToken();

        mockMvc.perform(post("/api/v1/me/addresses")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(addressPayload("123456", "ABCDEF")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value("Request validation failed"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2))
                .andExpect(jsonPath("$.fieldErrors[*].field", containsInAnyOrder("city", "postalCode")));
    }

    @Test
    void patchAddressRejectsInvalidValuesWithoutModifyingStoredAddressAndNormalizesValidValues() throws Exception {
        String token = createCustomerToken();

        MvcResult created = mockMvc.perform(post("/api/v1/me/addresses")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(addressPayload("Bengaluru", "560001")))
                .andExpect(status().isCreated())
                .andReturn();

        long addressId = objectMapper.readTree(created.getResponse().getContentAsByteArray()).get("id").asLong();

        // Invalid city and postal code on PATCH -> 400 and stored row unchanged
        mockMvc.perform(patch("/api/v1/me/addresses/{id}", addressId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(addressPayload("123456", "6000537")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2))
                .andExpect(jsonPath("$.fieldErrors[*].field", containsInAnyOrder("city", "postalCode")));

        for (String invalidPostal : List.of("111111", "123456", "912345")) {
            mockMvc.perform(patch("/api/v1/me/addresses/{id}", addressId)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(addressPayload("Bengaluru", invalidPostal)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("postalCode"))
                    .andExpect(jsonPath("$.fieldErrors[0].message").value("Invalid 6-digit Indian postal code"));
        }

        Map<String, Object> unchangedRow = jdbcTemplate.queryForMap(
                "SELECT city, postal_code FROM customer_addresses WHERE id = ?", addressId);
        assertThat(unchangedRow.get("city")).isEqualTo("Bengaluru");
        assertThat(unchangedRow.get("postal_code")).isEqualTo("560001");

        // Valid normalized values on PATCH -> 200 and stored normalized
        mockMvc.perform(patch("/api/v1/me/addresses/{id}", addressId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(addressPayload("  Navi   Mumbai  ", "560 002")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.city").value("Navi Mumbai"))
                .andExpect(jsonPath("$.postalCode").value("560002"));

        entityManager.flush();
        entityManager.clear();

        Map<String, Object> updatedRow = jdbcTemplate.queryForMap(
                "SELECT city, postal_code FROM customer_addresses WHERE id = ?", addressId);
        assertThat(updatedRow.get("city")).isEqualTo("Navi Mumbai");
        assertThat(updatedRow.get("postal_code")).isEqualTo("560002");
    }
}
