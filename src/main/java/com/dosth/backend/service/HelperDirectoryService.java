package com.dosth.backend.service;

import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.dto.HelperDirectoryProjection;
import com.dosth.backend.dto.HelperDirectoryResponse;
import com.dosth.backend.repository.HelperProfileRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class HelperDirectoryService {

    private final HelperProfileRepository helperProfileRepository;

    public HelperDirectoryService(HelperProfileRepository helperProfileRepository) {
        this.helperProfileRepository = helperProfileRepository;
    }

    @Transactional(readOnly = true)
    public HelperDirectoryResponse listHelpers() {
        return new HelperDirectoryResponse(helperProfileRepository.findDirectory()
                .stream()
                .map(this::toResponse)
                .toList());
    }

    @Transactional(readOnly = true)
    public HelperDirectoryItemResponse getHelper(Long id) {
        return helperProfileRepository.findDirectoryItem(id)
                .map(this::toResponse)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Helper not found"));
    }

    HelperDirectoryItemResponse toResponse(HelperDirectoryProjection row) {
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
                utc(row.updatedAt()),
                row.accountStatus()
        );
    }

    private OffsetDateTime utc(OffsetDateTime timestamp) {
        return timestamp == null ? null : timestamp.withOffsetSameInstant(ZoneOffset.UTC);
    }
}
