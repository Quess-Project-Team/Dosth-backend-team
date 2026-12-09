package com.dosth.backend.admin;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminCustomerSpecialCharacterNamePersistenceIntegrationTest extends AdminCustomerNamePersistenceTestSupport {
    @ParameterizedTest(name = "Bug_033 preserves customer and audit rows for rejected input [{index}]")
    @ValueSource(strings = {"@#$%", "!@#$%^&*", "---", "...", "😀", " ", "\u00a0", "Omm😀", "Omm@Parida"})
    void invalidNamesCannotPersistCombinedCustomerChanges(String name) throws Exception {
        assertRejectedNameLeavesDatabaseUntouched(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Anne-Marie", "O'Connor", "D’Arcy", "Anne‐Marie", "Anne‑Marie", "Jean·Luc",
            "A. P. Rao", "ସ୍ନେହାଶିଷ", "Jose\u0301 Álvarez"})
    void approvedPunctuationAndUnicodePersistAndReadBack(String name) throws Exception {
        assertAcceptedNamePersists(name, name);
    }

    @Test
    void validPunctuatedNameCanBeCombinedWithContactUpdates() throws Exception {
        String email = "punctuation-" + customerId + "@example.invalid";
        String phone = "+91" + (8_000_000_000L + customerId);
        mvc.perform(patch("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "  O'Connor  ",
                                "email", email.toUpperCase(java.util.Locale.ROOT), "phone", phone))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value("O'Connor"))
                .andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.phone").value(phone));
        entityManager.flush();
        entityManager.clear();
        Map<String, Object> stored = storedCustomer();
        assertThat(stored.get("full_name")).isEqualTo("O'Connor");
        assertThat(stored.get("email")).isEqualTo(email);
        assertThat(stored.get("phone")).isEqualTo(phone);
        assertThat(stored.get("status")).isEqualTo("ACTIVE");
        assertThat(auditCount()).isEqualTo(1);
    }

    @Test
    void omittedNamePreservesLegacyDataDuringAnEmailOnlyUpdate() throws Exception {
        jdbc.update("UPDATE customer_profiles SET full_name='---' WHERE user_id=?", customerId);
        String email = "legacy-" + customerId + "@example.invalid";
        mvc.perform(patch("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value("---"));
        entityManager.flush();
        entityManager.clear();
        assertThat(storedCustomer().get("full_name")).isEqualTo("---");
        assertThat(storedCustomer().get("email")).isEqualTo(email);
        assertThat(auditCount()).isEqualTo(1);
    }
}
