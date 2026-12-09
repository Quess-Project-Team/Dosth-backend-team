package com.dosth.backend.admin;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminCustomerNumericNamePersistenceIntegrationTest extends AdminCustomerNamePersistenceTestSupport {
    @ParameterizedTest(name = "Bug_032 preserves persisted customer for numeric input [{index}]")
    @ValueSource(strings = {"12345", "1234567890", "00000"})
    void rejectedNumericNamesCannotPersistCombinedProfileChanges(String name) throws Exception {
        assertRejectedNameLeavesDatabaseUntouched(name);
    }
}
