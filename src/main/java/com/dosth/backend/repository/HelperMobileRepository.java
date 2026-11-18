package com.dosth.backend.repository;

import com.dosth.backend.dto.HelperMobileDtos.*;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class HelperMobileRepository {
    private final JdbcTemplate jdbc;
    private final HelperCategoryRepository categories;

    public HelperMobileRepository(JdbcTemplate jdbc, HelperCategoryRepository categories) {
        this.jdbc = jdbc;
        this.categories = categories;
    }

    public Profile profile(long id) {
        return jdbc.queryForObject("""
                SELECT h.*,u.phone,COALESCE(k.status,'DRAFT') AS kyc_status
                FROM helper_profiles h JOIN users u ON u.id=h.user_id
                LEFT JOIN helper_kyc_applications k ON k.helper_id=h.user_id WHERE h.user_id=?
                """, (r, n) -> new Profile(id, r.getString("full_name"), r.getString("phone"),
                r.getString("photo_object_key"), r.getString("approval_status"), r.getString("kyc_status"),
                r.getBigDecimal("rating_average"), r.getInt("rating_count"), r.getBigDecimal("acceptance_rate"),
                categories.selected(id), r.getObject("created_at", OffsetDateTime.class),
                r.getObject("updated_at", OffsetDateTime.class)), id);
    }

    public void updateDisplayName(long id, String name) {
        int changed = jdbc.update("UPDATE helper_profiles SET full_name=?,updated_at=now() WHERE user_id=? AND full_name IS DISTINCT FROM ?",
                name, id, name);
        if (changed > 0) jdbc.update("""
                INSERT INTO audit_logs(actor_user_id,action,entity_type,entity_id)
                VALUES (?,'HELPER_SELF_PROFILE_UPDATED','HELPER',?)
                """, id, id);
    }

    public void locationSnapshot(long id, LocationRequest location, Instant now, long intervalSeconds) {
        jdbc.update("""
                INSERT INTO helper_locations(helper_id,location,updated_at)
                VALUES (?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?)
                ON CONFLICT(helper_id) DO UPDATE SET location=excluded.location,updated_at=excluded.updated_at
                WHERE helper_locations.updated_at<=excluded.updated_at-(? * interval '1 second')
                """, id, location.longitude(), location.latitude(), now.atOffset(ZoneOffset.UTC), intervalSeconds);
    }

}
