package com.dosth.backend.repository;

import com.dosth.backend.entity.CustomerAddress;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CustomerAddressRepository extends JpaRepository<CustomerAddress, Long> {

    List<CustomerAddress> findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(Long customerId);

    Optional<CustomerAddress> findByIdAndCustomerId(Long id, Long customerId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE CustomerAddress a SET a.isDefault = false WHERE a.customerId = :customerId")
    void clearDefaultAddresses(@Param("customerId") Long customerId);

    long countByCustomerId(Long customerId);
}
