package com.dosth.backend.helpers;

import com.dosth.backend.dto.HelperDirectoryProjection;
import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.repository.HelperProfileRepository;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class HelperProfileRepositoryIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private HelperProfileRepository repository;

    @Test
    void joinsOnlyHelperUsersAndIncludesEveryApprovalStatusInOrder() {
        HelperDirectoryFixtures.Fixture fixture = HelperDirectoryFixtures.insert(jdbcTemplate);

        List<HelperDirectoryProjection> rows = repository.findDirectory()
                .stream()
                .filter(row -> row.fullName().startsWith(fixture.marker()))
                .toList();

        assertThat(rows).extracting(HelperDirectoryProjection::userId)
                .containsExactly(fixture.approvedId(), fixture.pendingId(),
                        fixture.rejectedId(), fixture.suspendedId());
        assertThat(rows).extracting(HelperDirectoryProjection::approvalStatus)
                .containsExactly(HelperApprovalStatus.APPROVED, HelperApprovalStatus.PENDING_APPROVAL,
                        HelperApprovalStatus.REJECTED, HelperApprovalStatus.SUSPENDED);
        assertThat(rows).noneMatch(row -> row.userId().equals(fixture.wrongRoleId()));
        assertThat(rows.getFirst().fullName()).endsWith("-approved");
        assertThat(rows.getFirst().phone()).startsWith("+91");
        assertThat(rows.getFirst().ratingAverage()).isEqualByComparingTo("4.80");
        assertThat(rows.getFirst().ratingCount()).isEqualTo(126);
        assertThat(rows.getFirst().acceptanceRate()).isEqualByComparingTo("92.25");
        assertThat(rows.getFirst().approvedAt()).isNotNull();
        assertThat(rows.get(1).approvedAt()).isNull();
        assertThat(rows).allMatch(row -> row.photoObjectKey() == null);
    }
}
