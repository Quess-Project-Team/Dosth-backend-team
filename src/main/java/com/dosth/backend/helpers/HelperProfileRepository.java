package com.dosth.backend.helpers;

import com.dosth.backend.users.UserRole;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface HelperProfileRepository extends JpaRepository<HelperProfile, Long> {

    @Query("""
            select new com.dosth.backend.helpers.HelperDirectoryProjection(
                h.userId, h.fullName, u.phone, h.photoObjectKey,
                h.approvalStatus, h.ratingAverage, h.ratingCount,
                h.acceptanceRate, h.approvedAt, h.createdAt, h.updatedAt
            )
            from HelperProfile h
            join h.user u
            where u.role = :role
            order by h.createdAt desc, h.userId desc
            """)
    List<HelperDirectoryProjection> findDirectoryByRole(@Param("role") UserRole role);
}
