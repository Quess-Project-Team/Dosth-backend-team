package com.dosth.backend.admin;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminCustomerNumericNameRegressionTest extends AdminCustomerNameApiTestSupport {
    @ParameterizedTest(name = "Bug_032 rejects numeric customer name [{index}]")
    @ValueSource(strings = {"12345", "1234567890", "00000"})
    void rejectsNumericNamesBeforeAnyCustomerOrAuditInteraction(String name) throws Exception {
        assertRejectedName(name);
    }
}
