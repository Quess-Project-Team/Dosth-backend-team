package com.dosth.backend.admin;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminCustomerNumericNamePersistenceIntegrationTest extends AdminCustomerNamePersistenceTestSupport {
    @ParameterizedTest(name = "Admin customer profile PATCH is removed [{index}]")
    @ValueSource(strings = {"12345", "Omm Snehasish Parida", "ସ୍ନେହାଶିଷ"})
    void customerProfilePatchReturns405AndLeavesDatabaseUntouched(String name) throws Exception {
        mvc.perform(patch("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(java.util.Map.of("fullName", name))))
                .andExpect(status().isMethodNotAllowed());
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Original Customer"));
        assertThat(jdbc.queryForObject("SELECT full_name FROM customer_profiles WHERE user_id=?", String.class, customerId))
                .isEqualTo("Original Customer");
    }
}
