package com.dosth.backend.helpers;

import com.dosth.backend.users.UserRole;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HelperDirectoryService {

    private final HelperProfileRepository helperProfileRepository;

    public HelperDirectoryService(HelperProfileRepository helperProfileRepository) {
        this.helperProfileRepository = helperProfileRepository;
    }

    @Transactional(readOnly = true)
    public HelperDirectoryResponse listHelpers() {
        return new HelperDirectoryResponse(helperProfileRepository.findDirectoryByRole(UserRole.HELPER)
                .stream()
                .map(this::toResponse)
                .toList());
    }

    private HelperDirectoryItemResponse toResponse(HelperDirectoryProjection row) {
        return new HelperDirectoryItemResponse(
                row.userId(),
                row.fullName(),
                row.phone(),
                row.photoObjectKey(),
                row.approvalStatus(),
                row.ratingAverage(),
                row.ratingCount(),
                row.acceptanceRate(),
                utc(row.approvedAt()),
                utc(row.createdAt()),
                utc(row.updatedAt())
        );
    }

    private OffsetDateTime utc(OffsetDateTime timestamp) {
        return timestamp == null ? null : timestamp.withOffsetSameInstant(ZoneOffset.UTC);
    }
}
