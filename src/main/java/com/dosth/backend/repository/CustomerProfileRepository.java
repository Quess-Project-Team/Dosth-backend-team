package com.dosth.backend.repository;

import com.dosth.backend.entity.CustomerProfile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerProfileRepository extends JpaRepository<CustomerProfile, Long> {
    boolean existsByEmailIgnoreCaseAndUserIdNot(String email, Long userId);
}
