package com.dosth.backend.customer;

import com.dosth.backend.entity.CustomerAddress;
import com.dosth.backend.repository.CustomerAddressRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class CustomerAddressRepositoryIntegrationTest {

    @Autowired
    private CustomerAddressRepository addressRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void persistsAndRetrievesSavedAddresses() {
        String phone = "+91" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Long customerId = jdbcTemplate.queryForObject(
                "INSERT INTO users (phone, role, status) VALUES (?, 'CUSTOMER', 'ACTIVE'::user_status) RETURNING id",
                Long.class, phone
        );

        CustomerAddress address1 = new CustomerAddress(
                customerId,
                "HOME",
                "123 Brigade Road",
                "Flat 101",
                "Near Brigade Towers",
                "Bengaluru",
                "560025",
                new BigDecimal("12.9715987"),
                new BigDecimal("77.5945627"),
                true,
                "Leave at security"
        );
        addressRepository.save(address1);

        CustomerAddress address2 = new CustomerAddress(
                customerId,
                "WORK",
                "Manyata Tech Park",
                "Block G3",
                "Gate 2",
                "Bengaluru",
                "560045",
                new BigDecimal("13.0450000"),
                new BigDecimal("77.6200000"),
                false,
                "Call upon arrival"
        );
        addressRepository.save(address2);

        List<CustomerAddress> addresses = addressRepository.findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(customerId);

        assertThat(addresses).hasSize(2);
        assertThat(addresses.get(0).isDefault()).isTrue();
        assertThat(addresses.get(0).getLabel()).isEqualTo("HOME");
        assertThat(addresses.get(1).isDefault()).isFalse();
        assertThat(addresses.get(1).getLabel()).isEqualTo("WORK");

        // Clear default
        addressRepository.clearDefaultAddresses(customerId);
        List<CustomerAddress> afterClear = addressRepository.findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(customerId);
        assertThat(afterClear).allMatch(a -> !a.isDefault());
    }
}
