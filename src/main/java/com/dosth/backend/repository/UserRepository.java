package com.dosth.backend.repository;

import com.dosth.backend.dto.CustomerStatusSummary;
import com.dosth.backend.dto.CustomerSummaryProjection;
import com.dosth.backend.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.time.OffsetDateTime;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByPhone(String phone);

    boolean existsByPhoneAndIdNot(String phone, Long id);

    @Query(
        value = """
            SELECT u.id AS "id",
                   cp.full_name AS "fullName",
                   u.phone AS "phone",
                   cp.email AS "email",
                   u.status::text AS "status",
                   u.created_at AS "registeredAt"
            FROM users u
            LEFT JOIN customer_profiles cp ON cp.user_id = u.id
            WHERE u.role = 'CUSTOMER'
              AND (
                    CAST(:status AS text) IS NULL
                    OR (
                        CAST(:status AS text) = 'BLOCKED'
                        AND u.status::text IN ('SUSPENDED', 'DEACTIVATED')
                    )
                    OR u.status::text = CAST(:status AS text)
              )
              AND (
                    CAST(:search AS text) IS NULL
                    OR LOWER(COALESCE(cp.full_name, '')) LIKE LOWER(CONCAT('%', CAST(:search AS text), '%'))
                    OR u.phone LIKE CONCAT('%', CAST(:search AS text), '%')
                    OR LOWER(COALESCE(cp.email, '')) LIKE LOWER(CONCAT('%', CAST(:search AS text), '%'))
              )
              AND (CAST(:registeredFrom AS timestamptz) IS NULL OR u.created_at >= CAST(:registeredFrom AS timestamptz))
              AND (CAST(:registeredToExclusive AS timestamptz) IS NULL OR u.created_at < CAST(:registeredToExclusive AS timestamptz))
            ORDER BY
              CASE WHEN :sortBy = 'fullName' AND :sortDirection = 'ASC' THEN LOWER(cp.full_name) END ASC NULLS LAST,
              CASE WHEN :sortBy = 'fullName' AND :sortDirection = 'DESC' THEN LOWER(cp.full_name) END DESC NULLS LAST,
              CASE WHEN :sortBy = 'phone' AND :sortDirection = 'ASC' THEN u.phone END ASC NULLS LAST,
              CASE WHEN :sortBy = 'phone' AND :sortDirection = 'DESC' THEN u.phone END DESC NULLS LAST,
              CASE WHEN :sortBy = 'status' AND :sortDirection = 'ASC'
                   THEN CASE WHEN u.status::text = 'ACTIVE' THEN 'ACTIVE' ELSE 'BLOCKED' END END ASC NULLS LAST,
              CASE WHEN :sortBy = 'status' AND :sortDirection = 'DESC'
                   THEN CASE WHEN u.status::text = 'ACTIVE' THEN 'ACTIVE' ELSE 'BLOCKED' END END DESC NULLS LAST,
              CASE WHEN :sortBy = 'createdAt' AND :sortDirection = 'ASC' THEN u.created_at END ASC NULLS LAST,
              CASE WHEN :sortBy = 'createdAt' AND :sortDirection = 'DESC' THEN u.created_at END DESC NULLS LAST,
              u.id ASC
            """,
        countQuery = """
            SELECT COUNT(*)
            FROM users u
            LEFT JOIN customer_profiles cp ON cp.user_id = u.id
            WHERE u.role = 'CUSTOMER'
              AND (
                    CAST(:status AS text) IS NULL
                    OR (
                        CAST(:status AS text) = 'BLOCKED'
                        AND u.status::text IN ('SUSPENDED', 'DEACTIVATED')
                    )
                    OR u.status::text = CAST(:status AS text)
              )
              AND (
                    CAST(:search AS text) IS NULL
                    OR LOWER(COALESCE(cp.full_name, '')) LIKE LOWER(CONCAT('%', CAST(:search AS text), '%'))
                    OR u.phone LIKE CONCAT('%', CAST(:search AS text), '%')
                    OR LOWER(COALESCE(cp.email, '')) LIKE LOWER(CONCAT('%', CAST(:search AS text), '%'))
              )
              AND (CAST(:registeredFrom AS timestamptz) IS NULL OR u.created_at >= CAST(:registeredFrom AS timestamptz))
              AND (CAST(:registeredToExclusive AS timestamptz) IS NULL OR u.created_at < CAST(:registeredToExclusive AS timestamptz))
            """,
        nativeQuery = true
    )
    Page<CustomerSummaryProjection> searchCustomers(
            @Param("status") String status,
            @Param("search") String search,
            @Param("registeredFrom") OffsetDateTime registeredFrom,
            @Param("registeredToExclusive") OffsetDateTime registeredToExclusive,
            @Param("sortBy") String sortBy,
            @Param("sortDirection") String sortDirection,
            Pageable pageable
    );

    @Query(
        value = """
            SELECT COUNT(*) AS totalCustomers,
                   COALESCE(SUM(CASE WHEN u.status = 'ACTIVE' THEN 1 ELSE 0 END), 0) AS activeCustomers,
                   COALESCE(SUM(CASE WHEN u.status IN ('SUSPENDED', 'DEACTIVATED') THEN 1 ELSE 0 END), 0) AS blockedCustomers
            FROM users u
            WHERE u.role = 'CUSTOMER'
            """,
        nativeQuery = true
    )
    CustomerStatusSummary countCustomerSummary();

}