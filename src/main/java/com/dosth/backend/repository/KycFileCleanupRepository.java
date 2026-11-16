package com.dosth.backend.repository;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
@Repository
public class KycFileCleanupRepository {
    private final JdbcTemplate jdbc;
    public KycFileCleanupRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void reserve(String key) { schedule(key,OffsetDateTime.now().plusHours(1)); }
    public void schedule(String key,OffsetDateTime at) {
        jdbc.update("""
            INSERT INTO kyc_file_cleanup(object_key,available_at) VALUES (?,?)
            ON CONFLICT(object_key) DO UPDATE SET available_at=excluded.available_at
            """,key,at);
    }
    public void cancel(String key) { jdbc.update("DELETE FROM kyc_file_cleanup WHERE object_key=?",key); }
    public List<String> due() {
        return jdbc.query("SELECT object_key FROM kyc_file_cleanup WHERE available_at<=now() ORDER BY available_at LIMIT 100 FOR UPDATE SKIP LOCKED",
            (r,n)->r.getString(1));
    }
    public void retry(String key) {
        jdbc.update("UPDATE kyc_file_cleanup SET attempts=attempts+1,available_at=now()+interval '1 hour' WHERE object_key=?",key);
    }
}
