package com.dosth.backend.repository;
import com.dosth.backend.entity.*;
import java.sql.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class KycDocumentRepository {
    private final JdbcTemplate jdbc;
    public KycDocumentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public List<KycDocument> current(long helperId) {
        return jdbc.query("SELECT * FROM kyc_documents WHERE helper_id=? AND is_current AND deleted_at IS NULL ORDER BY document_type",this::map,helperId);
    }
    /** Bulk read path for customer discovery; keeps the current-document predicate identical to current(long). */
    public List<KycDocument> currentForHelpers(Collection<Long> helperIds) {
        List<Long> ids=helperIds==null?List.of():helperIds.stream().filter(Objects::nonNull).filter(id->id>0).distinct().toList();
        if(ids.isEmpty())return List.of();
        String placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        return jdbc.query("SELECT * FROM kyc_documents WHERE helper_id IN ("+placeholders+") AND is_current AND deleted_at IS NULL ORDER BY helper_id,document_type",
                this::map,ids.toArray());
    }
    public Optional<KycDocument> find(long helperId, long documentId) {
        return jdbc.query("SELECT * FROM kyc_documents WHERE helper_id=? AND id=? AND revision>0",this::map,helperId,documentId).stream().findFirst();
    }
    public int nextRevision(long helperId, KycDocumentType type) {
        return jdbc.queryForObject("SELECT COALESCE(max(revision),0)+1 FROM kyc_documents WHERE helper_id=? AND document_type=?",Integer.class,helperId,type.name());
    }
    public void retire(long id, boolean deleted) {
        jdbc.update("UPDATE kyc_documents SET is_current=false,deleted_at=CASE WHEN ? THEN now() ELSE deleted_at END WHERE id=?",deleted,id);
    }
    public long insert(long helperId, KycDocumentType type, String key, String originalName,
            String mediaType, long bytes, String sha256, int revision, Long previousId) {
        return jdbc.queryForObject("""
            INSERT INTO kyc_documents(helper_id,document_type,object_key,original_filename,media_type,
                size_bytes,sha256,uploaded_at,revision,is_current,supersedes_document_id)
            VALUES (?,?,?,?,?,?,?,now(),?,true,?) RETURNING id
            """,Long.class,helperId,type.name(),key,originalName,mediaType,bytes,sha256,revision,previousId);
    }
    public void review(long id, KycDocumentStatus status, long adminId, String reason) {
        jdbc.update("UPDATE kyc_documents SET status=CAST(? AS kyc_status),reviewed_by=?,review_reason=?,reviewed_at=now() WHERE id=?",
            status.name(),adminId,reason,id);
    }
    public boolean referencedBySubmission(long helperId, long documentId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM kyc_submissions s, jsonb_array_elements(s.documents) d
                WHERE s.helper_id=? AND (d->>'document_id')::bigint=?)
            """,Boolean.class,helperId,documentId));
    }
    public boolean currentKey(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM kyc_documents WHERE object_key=? AND is_current)",Boolean.class,key));
    }
    public void purged(String key) {
        jdbc.update("UPDATE kyc_documents SET file_purged_at=now() WHERE object_key=? AND NOT is_current",key);
    }
    private KycDocument map(ResultSet r, int row) throws SQLException {
        return new KycDocument(r.getLong("id"),r.getLong("helper_id"),
            KycDocumentType.valueOf(r.getString("document_type")),r.getString("object_key"),
            r.getString("original_filename"),r.getString("media_type"),r.getLong("size_bytes"),
            r.getString("sha256"),r.getInt("revision"),r.getBoolean("is_current"),
            KycDocumentStatus.valueOf(r.getString("status")),r.getString("review_reason"),
            r.getObject("reviewed_by",Long.class),r.getObject("uploaded_at",OffsetDateTime.class),
            r.getObject("reviewed_at",OffsetDateTime.class),r.getObject("deleted_at",OffsetDateTime.class),
            r.getObject("file_purged_at",OffsetDateTime.class));
    }
}
