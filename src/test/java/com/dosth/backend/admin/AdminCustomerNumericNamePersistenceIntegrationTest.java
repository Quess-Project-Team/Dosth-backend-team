package com.dosth.backend.admin;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminCustomerNumericNamePersistenceIntegrationTest extends AdminCustomerNamePersistenceTestSupport {
    @ParameterizedTest(name = "Bug_032 preserves persisted customer for numeric input [{index}]")
    @ValueSource(strings = {"12345", "1234567890", "00000", "१२३४५", "١٢٣٤٥", "１２３４５", "Omm123", "123Omm"})
    void rejectedNumericNamesCannotPersistCombinedProfileChanges(String name) throws Exception {
        assertRejectedNameLeavesDatabaseUntouched(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Omm Snehasish Parida", "ସ୍ନେହାଶିଷ", "Jose\u0301 Alvarez", "李 小龍"})
    void approvedNamesSurviveFlushClearAndSubsequentGet(String name) throws Exception {
        assertAcceptedNamePersists(name, name);
    }
}
