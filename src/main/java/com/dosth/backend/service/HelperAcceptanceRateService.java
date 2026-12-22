package com.dosth.backend.service;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recomputes helper_profiles.acceptance_rate from authoritative helper_job_offers rows.
 * Acquires the helper_profiles row lock first so concurrent transitions serialize safely
 * under PostgreSQL READ COMMITTED isolation.
 */
@Service
public class HelperAcceptanceRateService {

    private static final BigDecimal ZERO_RATE = new BigDecimal("0.00");

    private final JdbcTemplate jdbc;

    public HelperAcceptanceRateService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public BigDecimal recalculate(long helperId) {
        if (helperId <= 0) {
            return ZERO_RATE;
        }
        List<Long> locked = jdbc.query(
                "SELECT user_id FROM helper_profiles WHERE user_id = ? FOR UPDATE",
                (rs, rowNum) -> rs.getLong(1),
                helperId
        );
        if (locked.isEmpty()) {
            return ZERO_RATE;
        }
        BigDecimal updated = jdbc.queryForObject("""
                UPDATE helper_profiles hp
                SET acceptance_rate = COALESCE((
                        SELECT ROUND(
                            100.0 * COUNT(*) FILTER (WHERE o.status = 'ACCEPTED')
                            / NULLIF(COUNT(*) FILTER (WHERE o.status IN ('ACCEPTED', 'REJECTED', 'EXPIRED')), 0),
                            2
                        )
                        FROM helper_job_offers o
                        WHERE o.helper_id = hp.user_id
                    ), 0.00)
                WHERE hp.user_id = ?
                RETURNING acceptance_rate
                """, BigDecimal.class, helperId);
        return updated != null ? updated : ZERO_RATE;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void recalculateAll(Collection<Long> helperIds) {
        if (helperIds == null || helperIds.isEmpty()) {
            return;
        }
        helperIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> id > 0)
                .distinct()
                .sorted()
                .forEach(this::recalculate);
    }
}
