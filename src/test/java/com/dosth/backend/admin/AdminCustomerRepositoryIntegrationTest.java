package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.dosth.backend.dto.CustomerStatusSummary;
import com.dosth.backend.dto.CustomerSummaryProjection;
import com.dosth.backend.repository.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@Transactional
class AdminCustomerRepositoryIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Test
    void blockedFilterUsesCustomerStatusesAndSummaryCountsMatch() {
        String marker = "customer-filter-" + UUID.randomUUID();
        CustomerStatusSummary before = userRepository.countCustomerSummary();

        Long activeId = insertCustomer(marker + "-active", "ACTIVE");
        Long suspendedId = insertCustomer(marker + "-suspended", "SUSPENDED");
        Long deactivatedId = insertCustomer(marker + "-deactivated", "DEACTIVATED");

        Page<CustomerSummaryProjection> blocked = userRepository.searchCustomers(
                "BLOCKED",
                marker,
                null,
                null,
                "createdAt",
                "DESC",
                PageRequest.of(0, 10)
        );
        Page<CustomerSummaryProjection> active = userRepository.searchCustomers(
                "ACTIVE",
                marker,
                null,
                null,
                "createdAt",
                "DESC",
                PageRequest.of(0, 10)
        );

        assertThat(blocked.getContent())
                .extracting(CustomerSummaryProjection::getId)
                .containsExactlyInAnyOrder(suspendedId, deactivatedId);
        assertThat(blocked.getTotalElements()).isEqualTo(2);
        assertThat(active.getContent())
                .extracting(CustomerSummaryProjection::getId)
                .containsExactly(activeId);
        assertThat(active.getTotalElements()).isEqualTo(1);

        CustomerStatusSummary after = userRepository.countCustomerSummary();
        assertThat(after.getTotalCustomers() - before.getTotalCustomers()).isEqualTo(3);
        assertThat(after.getActiveCustomers() - before.getActiveCustomers()).isEqualTo(1);
        assertThat(after.getBlockedCustomers() - before.getBlockedCustomers()).isEqualTo(2);
    }

    @Test
    void customerSearchIncludesEmailAndProjectsIt() {
        String email = "customer-" + UUID.randomUUID() + "@example.com";
        Long customerId = insertCustomer("Email Search Customer", "ACTIVE");
        jdbcTemplate.update(
                "UPDATE customer_profiles SET email = ? WHERE user_id = ?",
                email,
                customerId
        );

        Page<CustomerSummaryProjection> customers = userRepository.searchCustomers(
                null,
                email.toUpperCase(java.util.Locale.ROOT),
                null,
                null,
                "createdAt",
                "DESC",
                PageRequest.of(0, 10)
        );

        assertThat(customers.getTotalElements()).isEqualTo(1);
        assertThat(customers.getContent()).singleElement()
                .satisfies(customer -> assertThat(customer.getEmail()).isEqualTo(email));
    }

    private Long insertCustomer(String fullName, String status) {
        String phone = "+" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        Long customerId = jdbcTemplate.queryForObject(
                """
                INSERT INTO users (phone, role, status)
                VALUES (?, 'CUSTOMER', CAST(? AS user_status))
                RETURNING id
                """,
                Long.class,
                phone,
                status
        );
        jdbcTemplate.update(
                "INSERT INTO customer_profiles (user_id, full_name) VALUES (?, ?)",
                customerId,
                fullName
        );
        return customerId;
    }
}
