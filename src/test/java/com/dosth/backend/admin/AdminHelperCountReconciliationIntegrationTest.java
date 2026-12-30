package com.dosth.backend.admin;

import com.dosth.backend.dto.AdminDashboardResponse.HelperMetrics;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.service.AdminDashboardService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Connection-local fixture tables are rolled back; public tables are never cleared. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "DOSTH_HELPER_MOBILE_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class AdminHelperCountReconciliationIntegrationTest {
    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        String url = System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if (url == null || !url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")) {
            throw new IllegalStateException("A dedicated existing test database is required");
        }
        registry.add("spring.datasource.url", () -> url);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired AdminDashboardService dashboard;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired MockMvc mvc;
    @Autowired JwtEncoder encoder;

    @BeforeEach
    void isolatedPopulation() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).startsWith("dosth_helper_mobile_test_");
        jdbc.execute("CREATE TEMP TABLE users (LIKE public.users INCLUDING DEFAULTS) ON COMMIT DROP");
        jdbc.execute("CREATE TEMP TABLE helper_profiles (LIKE public.helper_profiles INCLUDING DEFAULTS) ON COMMIT DROP");
    }

    private void helper(long id, String account, String approval) {
        jdbc.update("INSERT INTO users(id,phone,role,status,created_at,updated_at) VALUES (?,?,'HELPER',?::user_status,'2020-01-02T00:00:00Z','2020-01-02T00:00:00Z')",
                id, "+919" + String.format("%09d", id), account);
        if (approval != null) {
            jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Count Fixture',?::helper_approval_status)", id, approval);
        }
    }

    private HelperMetrics metrics() {
        return dashboard.getDashboard(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 3)).helpers();
    }

    @Test
    void emptyPopulationReturnsZerosAndAllExistingApprovalKeys() {
        HelperMetrics m = metrics();
        assertThat(List.of(m.total(), m.activeAccounts(), m.newInRange(), m.activeApprovedHelpers(),
                m.activePendingHelpers(), m.suspendedHelpers(), m.deactivatedHelpers())).containsOnly(0L);
        assertThat(m.byApprovalStatus()).isEqualTo(Map.of("APPROVED", 0L, "PENDING_APPROVAL", 0L, "REJECTED", 0L, "SUSPENDED", 0L));
    }

    @ParameterizedTest
    @EnumSource(UserStatus.class)
    void accountAndApprovalDimensionsStayIndependent(UserStatus account) {
        List<String> approvals = List.of("APPROVED", "PENDING_APPROVAL", "REJECTED", "SUSPENDED");
        for (int i = 0; i < approvals.size(); i++) helper(100 + i, account.name(), approvals.get(i));
        HelperMetrics m = metrics();
        assertThat(m.total()).isEqualTo(4);
        assertThat(m.activeAccounts()).isEqualTo(account == UserStatus.ACTIVE ? 4 : 0);
        assertThat(m.activeApprovedHelpers()).isEqualTo(account == UserStatus.ACTIVE ? 1 : 0);
        assertThat(m.activePendingHelpers()).isEqualTo(account == UserStatus.ACTIVE ? 1 : 0);
        assertThat(m.suspendedHelpers()).isEqualTo(account == UserStatus.SUSPENDED ? 4 : 0);
        assertThat(m.deactivatedHelpers()).isEqualTo(account == UserStatus.DEACTIVATED ? 4 : 0);
        assertThat(m.byApprovalStatus().values()).containsOnly(1L);
    }

    @Test
    void mixedPopulationKeepsUnprofiledAccountsAndExcludesOtherRoles() {
        helper(101, "ACTIVE", "APPROVED");
        helper(102, "ACTIVE", "PENDING_APPROVAL");
        helper(103, "ACTIVE", "REJECTED");
        helper(104, "ACTIVE", "SUSPENDED");
        helper(105, "SUSPENDED", "APPROVED");
        helper(106, "DEACTIVATED", "APPROVED");
        helper(107, "ACTIVE", null);
        jdbc.update("INSERT INTO users(id,phone,role,status) VALUES (108,'+919999999998','CUSTOMER','ACTIVE')");
        HelperMetrics m = metrics();
        assertThat(m.total()).isEqualTo(7);
        assertThat(m.activeAccounts()).isEqualTo(5);
        assertThat(m.activeApprovedHelpers()).isEqualTo(1);
        assertThat(m.activePendingHelpers()).isEqualTo(1);
        assertThat(m.suspendedHelpers()).isEqualTo(1);
        assertThat(m.deactivatedHelpers()).isEqualTo(1);
        assertThat(m.byApprovalStatus()).containsEntry("APPROVED", 3L);
        assertThat(m.newInRange()).isEqualTo(7);
        HelperMetrics otherRange = dashboard.getDashboard(LocalDate.of(2021, 1, 1), LocalDate.of(2021, 1, 3)).helpers();
        assertThat(otherRange.newInRange()).isZero();
        assertThat(otherRange.activeAccounts()).isEqualTo(m.activeAccounts());
        assertThat(otherRange.activeApprovedHelpers()).isEqualTo(m.activeApprovedHelpers());
        // No KYC application/document is created: profile approval is not KYC approval.
    }

    @Test
    void childRowsAndOnlinePresenceDoNotMultiplyOrRedefineAccountCounts() {
        long id = 900000101L;
        helper(id, "ACTIVE", "APPROVED");
        jdbc.execute("CREATE TEMP TABLE helper_categories(helper_id bigint, category_id bigint) ON COMMIT DROP");
        jdbc.update("INSERT INTO helper_categories VALUES (?,1),(?,2),(?,3)", id, id, id);
        HelperMetrics before = metrics();
        try {
            presence.online(id, Instant.now());
            assertThat(metrics()).isEqualTo(before);
        } finally {
            presence.offline(id);
        }
        assertThat(metrics()).isEqualTo(before);
        assertThat(before.total()).isEqualTo(1);
        assertThat(before.activeApprovedHelpers()).isEqualTo(1);
    }

    @Test
    void dashboardJsonRetainsExistingFieldsAndAddsExplicitNumericAggregates() throws Exception {
        helper(101, "ACTIVE", "APPROVED");
        helper(102, "ACTIVE", "PENDING_APPROVAL");
        String token = AdminTestSupport.generateToken(encoder, "dosth-backend", "dosth-admin", 999991L, "ADMIN");
        mvc.perform(get("/api/v1/admin/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.helpers.total").value(2))
                .andExpect(jsonPath("$.helpers.activeAccounts").value(2))
                .andExpect(jsonPath("$.helpers.newInRange").isNumber())
                .andExpect(jsonPath("$.helpers.byApprovalStatus.APPROVED").value(1))
                .andExpect(jsonPath("$.helpers.byApprovalStatus.PENDING_APPROVAL").value(1))
                .andExpect(jsonPath("$.helpers.activeApprovedHelpers").value(1))
                .andExpect(jsonPath("$.helpers.activePendingHelpers").value(1))
                .andExpect(jsonPath("$.helpers.suspendedHelpers").value(0))
                .andExpect(jsonPath("$.helpers.deactivatedHelpers").value(0));
    }
}
