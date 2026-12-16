package com.dosth.backend.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class LegalDocumentRepository {

    private final JdbcTemplate jdbcTemplate;

    public LegalDocumentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<LegalDocumentRow> findByAudienceAndDocType(String audience, String docType) {
        List<LegalDocumentRow> rows = jdbcTemplate.query(
                """
                SELECT id, audience, doc_type, content, version, updated_at, updated_by
                FROM legal_documents
                WHERE audience = ?
                  AND doc_type = ?
                """,
                this::mapRow,
                audience,
                docType
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<LegalDocumentRow> findAllOrdered() {
        return jdbcTemplate.query(
                """
                SELECT id, audience, doc_type, content, version, updated_at, updated_by
                FROM legal_documents
                ORDER BY CASE audience WHEN 'CUSTOMER' THEN 1 ELSE 2 END,
                         CASE doc_type WHEN 'TERMS' THEN 1 ELSE 2 END
                """,
                this::mapRow
        );
    }

    /** Atomically updates a legal document only if its version matches {@code expectedVersion}. */
    public Optional<LegalDocumentRow> updateIfVersionMatches(
            String audience,
            String docType,
            String content,
            int expectedVersion,
            Long adminUserId
    ) {
        List<LegalDocumentRow> updated = jdbcTemplate.query(
                """
                UPDATE legal_documents
                SET content = ?,
                    version = version + 1,
                    updated_at = NOW(),
                    updated_by = ?
                WHERE audience = ?
                  AND doc_type = ?
                  AND version = ?
                RETURNING id, audience, doc_type, content, version, updated_at, updated_by
                """,
                this::mapRow,
                content,
                adminUserId,
                audience,
                docType,
                expectedVersion
        );
        return updated.isEmpty() ? Optional.empty() : Optional.of(updated.get(0));
    }

    private LegalDocumentRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new LegalDocumentRow(
                rs.getLong("id"),
                rs.getString("audience"),
                rs.getString("doc_type"),
                rs.getString("content"),
                rs.getInt("version"),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("updated_by", Long.class)
        );
    }

    public record LegalDocumentRow(
            Long id,
            String audience,
            String docType,
            String content,
            int version,
            OffsetDateTime updatedAt,
            Long updatedBy
    ) {
    }
}
