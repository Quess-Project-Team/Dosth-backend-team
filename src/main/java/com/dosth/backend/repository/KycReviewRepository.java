package com.dosth.backend.repository;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
@Repository
public class KycReviewRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public KycReviewRepository(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    public void snapshot(long helperId,int number,Object personal,Object categories,Object documents) {
        jdbc.update("""
            INSERT INTO kyc_submissions(helper_id,submission_number,personal_information,categories,documents)
            VALUES (?,?,?::jsonb,?::jsonb,?::jsonb)
            """,helperId,number,write(personal),write(categories),write(documents));
    }
    public List<Map<String,Object>> snapshots(long helperId) {
        return jdbc.query("SELECT * FROM kyc_submissions WHERE helper_id=? ORDER BY submission_number",
            (r,n)->Map.of("submission_number",r.getInt("submission_number"),
                "personal_information",read(r.getString("personal_information")),
                "categories",read(r.getString("categories")),"documents",read(r.getString("documents")),
                "submitted_at",r.getObject("submitted_at",java.time.OffsetDateTime.class)),helperId);
    }
    /** Returns only the document IDs snapshotted for this exact submitted application revision. */
    public List<Long> submissionDocumentIds(long helperId,int submissionNumber) {
        return jdbc.query("""
            SELECT (d.document->>'document_id')::bigint
            FROM kyc_submissions s
            CROSS JOIN LATERAL jsonb_array_elements(s.documents) AS d(document)
            WHERE s.helper_id=? AND s.submission_number=?
            ORDER BY (d.document->>'document_id')::bigint
            """,(r,n)->r.getLong(1),helperId,submissionNumber);
    }
    public void event(long helperId,int number,long actor,String event,String from,String to,
            String remarks,Object decisions,Object corrections) {
        jdbc.update("""
            INSERT INTO kyc_review_events(helper_id,submission_number,actor_user_id,event_type,
                from_status,to_status,remarks,document_decisions,correction_fields)
            VALUES (?,?,?,?,?,?,?,?::jsonb,?::jsonb)
            """,helperId,number,actor,event,from,to,remarks,write(decisions),write(corrections));
        jdbc.update("""
            INSERT INTO audit_logs(actor_user_id,action,entity_type,entity_id)
            VALUES (?,?,'HELPER_KYC',?)
            """,actor,"KYC_"+event,helperId);
    }
    public List<Map<String,Object>> history(long helperId) {
        return jdbc.query("SELECT * FROM kyc_review_events WHERE helper_id=? ORDER BY id",(r,n)->{
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("event_id",r.getLong("id"));m.put("submission_number",r.getInt("submission_number"));
            m.put("event_type",r.getString("event_type"));m.put("actor_user_id",r.getLong("actor_user_id"));
            m.put("from_status",r.getString("from_status"));m.put("to_status",r.getString("to_status"));
            m.put("remarks",r.getString("remarks"));m.put("document_decisions",read(r.getString("document_decisions")));
            m.put("correction_fields",read(r.getString("correction_fields")));
            m.put("created_at",r.getObject("created_at",java.time.OffsetDateTime.class));return m;
        },helperId);
    }
    public void access(long actor,long documentId) {
        jdbc.update("INSERT INTO audit_logs(actor_user_id,action,entity_type,entity_id) VALUES (?,'KYC_DOCUMENT_VIEWED','KYC_DOCUMENT',?)",actor,documentId);
    }
    public String write(Object value) {
        try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException("KYC serialization failed"); }
    }
    private JsonNode read(String value) {
        try { return json.readTree(value); } catch(Exception e) { throw new IllegalStateException("KYC history unavailable"); }
    }
}
