package com.dosth.backend.repository;
import com.dosth.backend.entity.*;
import com.dosth.backend.config.KycProfilePhotoProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class KycApplicationRepository {
    private final JdbcTemplate jdbc;
    private final KycProfilePhotoProperties profilePhotoProperties;
    public KycApplicationRepository(JdbcTemplate jdbc, KycProfilePhotoProperties profilePhotoProperties) {
        this.jdbc = jdbc;
        this.profilePhotoProperties = profilePhotoProperties;
    }
    public Optional<KycApplication> find(long helperId) {
        return jdbc.query("SELECT * FROM helper_kyc_applications WHERE helper_id = ?", this::map, helperId).stream().findFirst();
    }
    /** Caller first locks helper/user, then application. Creates lazily inside the same transaction. */
    public KycApplication lockOrCreate(long helperId) {
        jdbc.update("INSERT INTO helper_kyc_applications(helper_id,profile_photo_required) VALUES (?,?) ON CONFLICT DO NOTHING",
            helperId,profilePhotoProperties.isRequireForNewApplications());
        return jdbc.queryForObject("SELECT * FROM helper_kyc_applications WHERE helper_id = ? FOR UPDATE", this::map, helperId);
    }
    public void savePersonal(long id, Map<String,Object> p) {
        jdbc.update("""
            UPDATE helper_kyc_applications SET full_legal_name=?,date_of_birth=?,address_line1=?,
                address_line2=?,city=?,state=?,pin_code=? WHERE helper_id=?
            """, p.get("full_legal_name"), p.get("date_of_birth"), p.get("address_line1"),
                p.get("address_line2"), p.get("city"), p.get("state"), p.get("pin_code"), id);
    }
    public void touch(long id) {
        jdbc.update("UPDATE helper_kyc_applications SET version=version+1,updated_at=now() WHERE helper_id=?", id);
    }
    public void requireProfilePhoto(long id) {
        jdbc.update("UPDATE helper_kyc_applications SET profile_photo_required=true WHERE helper_id=?",id);
    }
    public void submit(long id) {
        jdbc.update("""
            UPDATE helper_kyc_applications SET status='SUBMITTED',submission_number=submission_number+1,
                reviewer_user_id=NULL,review_remarks=NULL,review_started_at=NULL,reviewed_at=NULL,
                submitted_at=now() WHERE helper_id=?
            """, id);
    }
    public void startReview(long id, long adminId) {
        jdbc.update("""
            UPDATE helper_kyc_applications SET status='IN_REVIEW',reviewer_user_id=?,
                review_started_at=now() WHERE helper_id=?
            """, adminId, id);
    }
    public void decide(long id, String status, long adminId, String remarks) {
        jdbc.update("""
            UPDATE helper_kyc_applications SET status=?,reviewer_user_id=?,review_remarks=?,
                reviewed_at=now() WHERE helper_id=?
            """, status, adminId, remarks, id);
    }
    public List<KycApplication> queue(String status, int page, int size) {
        return jdbc.query("""
            SELECT * FROM helper_kyc_applications WHERE status <> 'DRAFT' AND (?::text IS NULL OR status=?)
            ORDER BY CASE WHEN status IN ('SUBMITTED','IN_REVIEW') THEN 0 ELSE 1 END ASC, submitted_at DESC, helper_id DESC LIMIT ? OFFSET ?
            """, this::map, status, status, size, (long)page * size);
    }
    public long queueCount(String status) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM helper_kyc_applications WHERE status <> 'DRAFT' AND (?::text IS NULL OR status=?)
            """, Long.class, status, status);
    }
    private KycApplication map(ResultSet r, int row) throws SQLException {
        return new KycApplication(r.getLong("helper_id"),r.getString("full_legal_name"),
            r.getObject("date_of_birth",LocalDate.class),r.getString("address_line1"),r.getString("address_line2"),
            r.getString("city"),r.getString("state"),r.getString("pin_code"),
            KycApplicationStatus.valueOf(r.getString("status")),r.getBoolean("profile_photo_required"),
            r.getLong("version"),r.getInt("submission_number"),
            r.getObject("reviewer_user_id",Long.class),r.getString("review_remarks"),
            r.getObject("submitted_at",OffsetDateTime.class),r.getObject("review_started_at",OffsetDateTime.class),
            r.getObject("reviewed_at",OffsetDateTime.class),r.getObject("created_at",OffsetDateTime.class),
            r.getObject("updated_at",OffsetDateTime.class));
    }
}
