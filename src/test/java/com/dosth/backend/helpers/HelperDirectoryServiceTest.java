package com.dosth.backend.helpers;

import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.dto.HelperDirectoryProjection;
import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.HelperProfileRepository;
import com.dosth.backend.service.HelperDirectoryService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

@ExtendWith(MockitoExtension.class)
class HelperDirectoryServiceTest {

    @Mock
    private HelperProfileRepository repository;

    @InjectMocks
    private HelperDirectoryService service;

    @Test
    void mapsStoredValuesAndNormalizesTimestampsToUtc() {
        OffsetDateTime localTime = OffsetDateTime.parse("2026-10-12T09:30:00+05:30");
        when(repository.findDirectory()).thenReturn(List.of(
                new HelperDirectoryProjection(42L, "Example Helper", "+919000010042", null,
                        HelperApprovalStatus.APPROVED, new BigDecimal("4.80"), 126,
                        new BigDecimal("92.25"), localTime, localTime, localTime, UserStatus.SUSPENDED)));

        HelperDirectoryItemResponse item = service.listHelpers().data().getFirst();

        assertThat(item.userId()).isEqualTo(42L);
        assertThat(item.phone()).isEqualTo("+919000010042");
        assertThat(item.photoObjectKey()).isNull();
        assertThat(item.accountStatus()).isEqualTo(UserStatus.SUSPENDED);
        assertThat(item.approvalStatus()).isEqualTo(HelperApprovalStatus.APPROVED);
        assertThat(item.ratingAverage()).isEqualByComparingTo("4.80");
        assertThat(item.ratingCount()).isEqualTo(126);
        assertThat(item.acceptanceRate()).isEqualByComparingTo("92.25");
        assertThat(item.approvedAt()).isEqualTo(OffsetDateTime.parse("2026-10-12T04:00:00Z"));
        assertThat(item.createdAt().getOffset()).isEqualTo(java.time.ZoneOffset.UTC);
        verify(repository).findDirectory();
    }

    @Test
    void returnsEmptyDataForEmptyDirectory() {
        when(repository.findDirectory()).thenReturn(List.of());

        assertThat(service.listHelpers().data()).isEmpty();
    }

    @Test
    void preservesNullableApprovalDate() {
        OffsetDateTime created = OffsetDateTime.parse("2026-10-01T08:15:00Z");
        when(repository.findDirectory()).thenReturn(List.of(
                new HelperDirectoryProjection(43L, "Pending Helper", "+919000010043", null,
                        HelperApprovalStatus.PENDING_APPROVAL, BigDecimal.ZERO, 0,
                        BigDecimal.ZERO, null, created, created, UserStatus.ACTIVE)));

        assertThat(service.listHelpers().data().getFirst().approvedAt()).isNull();
    }

    @Test
    void propagatesDatabaseFailure() {
        when(repository.findDirectory())
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        assertThatThrownBy(service::listHelpers)
                .isInstanceOf(DataAccessResourceFailureException.class);
    }
}
