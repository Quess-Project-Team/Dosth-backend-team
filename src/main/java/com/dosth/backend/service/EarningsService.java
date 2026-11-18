package com.dosth.backend.service;

import com.dosth.backend.dto.HelperEarningsResponse;
import com.dosth.backend.dto.HelperLedgerEntryResponse;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EarningsService {

    private final JdbcTemplate jdbcTemplate;

    public EarningsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public HelperEarningsResponse getHelperEarnings(Long helperUserId, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = safePage * safeSize;

        BigDecimal totalEarned = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM ledger_entries WHERE beneficiary = 'HELPER' AND user_id = ?",
                BigDecimal.class,
                helperUserId
        );
        if (totalEarned == null) {
            totalEarned = BigDecimal.ZERO;
        }

        Integer totalJobs = jdbcTemplate.queryForObject(
                "SELECT count(DISTINCT booking_id) FROM ledger_entries WHERE beneficiary = 'HELPER' AND user_id = ?",
                Integer.class,
                helperUserId
        );
        int jobs = totalJobs != null ? totalJobs : 0;

        Long totalEntries = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE beneficiary = 'HELPER' AND user_id = ?",
                Long.class,
                helperUserId
        );
        long total = totalEntries != null ? totalEntries : 0L;

        String listSql = """
            SELECT id, booking_id, payment_id, amount, created_at
            FROM ledger_entries
            WHERE beneficiary = 'HELPER' AND user_id = ?
            ORDER BY created_at DESC
            LIMIT ? OFFSET ?
            """;

        List<HelperLedgerEntryResponse> entries = jdbcTemplate.query(listSql, (rs, rowNum) -> new HelperLedgerEntryResponse(
                rs.getLong("id"),
                rs.getLong("booking_id"),
                rs.getLong("payment_id"),
                rs.getBigDecimal("amount"),
                rs.getTimestamp("created_at").toInstant()
        ), helperUserId, safeSize, offset);

        int totalPages = safeSize > 0 ? (int) Math.ceil((double) total / safeSize) : 0;

        return new HelperEarningsResponse(totalEarned, jobs, entries, safePage, safeSize, total, totalPages);
    }
}
