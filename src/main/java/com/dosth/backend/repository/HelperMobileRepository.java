package com.dosth.backend.repository;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.dto.ProfilePictureUrls;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class HelperMobileRepository {
    private static final String COMPLETED = """
            (b.status IN ('COMPLETED','PAID') OR
             (b.status='DISPUTED' AND EXISTS (SELECT 1 FROM job_sessions s WHERE s.booking_id=b.id AND s.ended_at IS NOT NULL)))
            """;
    private static final String EARNINGS_FROM = """
            FROM bookings b JOIN billing_records br ON br.booking_id=b.id
            JOIN categories c ON c.id=b.category_id
            WHERE b.helper_id=:helper AND
            """ + COMPLETED + """
            AND (CAST(:from AS timestamptz) IS NULL OR br.calculated_at>=CAST(:from AS timestamptz))
            AND (CAST(:to AS timestamptz) IS NULL OR br.calculated_at<CAST(:to AS timestamptz))
            """;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final HelperCategoryRepository categories;

    public HelperMobileRepository(JdbcTemplate jdbc, HelperCategoryRepository categories) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.categories = categories;
    }

    public Profile profile(long id) {
        return jdbc.queryForObject("""
                SELECT h.*,u.phone,u.status::text AS account_status,COALESCE(k.status,'DRAFT') AS kyc_status
                FROM helper_profiles h JOIN users u ON u.id=h.user_id
                LEFT JOIN helper_kyc_applications k ON k.helper_id=h.user_id WHERE h.user_id=?
                """, (r, n) -> {
            String version = null;
            var meta = r.getMetaData();
            if (hasColumn(meta, "photo_size_bytes")
                    && hasColumn(meta, "photo_media_type")
                    && hasColumn(meta, "photo_sha256")) {
                long photoSize = r.getLong("photo_size_bytes");
                boolean hasPhotoSize = !r.wasNull() && photoSize > 0;
                if (r.getString("photo_object_key") != null
                        && r.getString("photo_media_type") != null
                        && hasPhotoSize) {
                    version = ProfilePictureUrls.versionToken(r.getString("photo_sha256"));
                }
            }
            String nickname = hasColumn(meta, "nickname") ? r.getString("nickname") : null;
            return new Profile(id, r.getString("full_name"), nickname, r.getString("phone"),
                    r.getString("photo_object_key"), r.getString("approval_status"), r.getString("kyc_status"),
                    r.getBigDecimal("rating_average"), r.getInt("rating_count"), r.getBigDecimal("acceptance_rate"),
                    categories.selected(id), r.getObject("created_at", OffsetDateTime.class),
                    r.getObject("updated_at", OffsetDateTime.class), r.getString("account_status"),
                    version != null, version);
        }, id);
    }

    private static boolean hasColumn(java.sql.ResultSetMetaData meta, String name) throws java.sql.SQLException {
        int count = meta.getColumnCount();
        for (int i = 1; i <= count; i++) {
            if (name.equalsIgnoreCase(meta.getColumnLabel(i))) {
                return true;
            }
        }
        return false;
    }

    public void updateNickname(long id, String nickname) {
        int changed = jdbc.update("UPDATE helper_profiles SET nickname=?,updated_at=now() WHERE user_id=? AND nickname IS DISTINCT FROM ?",
                nickname, id, nickname);
        if (changed > 0) jdbc.update("""
                INSERT INTO audit_logs(actor_user_id,action,entity_type,entity_id)
                VALUES (?,'HELPER_SELF_PROFILE_UPDATED','HELPER',?)
                """, id, id);
    }

    public int withdrawPendingOffersForCategories(long helperId, List<Long> removedCategoryIds, Instant now) {
        if (removedCategoryIds == null || removedCategoryIds.isEmpty()) {
            return 0;
        }
        var args = new org.springframework.jdbc.core.namedparam.MapSqlParameterSource()
                .addValue("helperId", helperId)
                .addValue("now", now.atOffset(ZoneOffset.UTC))
                .addValue("categoryIds", removedCategoryIds);
        return named.update("""
                UPDATE helper_job_offers
                SET status = 'WITHDRAWN', responded_at = :now
                WHERE helper_id = :helperId
                  AND status = 'PENDING'
                  AND booking_id IN (SELECT id FROM bookings WHERE category_id IN (:categoryIds))
                """, args);
    }

    public boolean hasActiveCategory(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_categories hc JOIN categories c ON c.id=hc.category_id WHERE hc.helper_id=? AND c.active)",Boolean.class,id));
    }

    public long completedJobs(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM bookings b WHERE b.helper_id=? AND " + COMPLETED, Long.class, id);
    }

    public long activeBookingCount(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM bookings WHERE helper_id=? AND status IN ('ASSIGNED','EN_ROUTE','STARTED')", Long.class, id);
    }

    public List<ActiveBooking> activeBookings(long id) {
        return jdbc.query("""
                SELECT b.id,b.status::text,b.booking_type::text,c.name,b.scheduled_at,s.started_at
                FROM bookings b JOIN categories c ON c.id=b.category_id
                LEFT JOIN job_sessions s ON s.booking_id=b.id
                WHERE b.helper_id=? AND b.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                ORDER BY b.scheduled_at ASC NULLS FIRST,b.id ASC LIMIT 10
                """, (r, n) -> new ActiveBooking(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                r.getObject(5, OffsetDateTime.class), r.getObject(6, OffsetDateTime.class)), id);
    }

    public void locationSnapshot(long id, LocationRequest location, Instant now, long intervalSeconds) {
        jdbc.update("""
                INSERT INTO helper_locations(helper_id,location,updated_at)
                VALUES (?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?)
                ON CONFLICT(helper_id) DO UPDATE SET location=excluded.location,updated_at=excluded.updated_at
                WHERE helper_locations.updated_at<=excluded.updated_at-(? * interval '1 second')
                """, id, location.longitude(), location.latitude(), now.atOffset(ZoneOffset.UTC), intervalSeconds);
    }

    public EarningsPage earnings(long id, OffsetDateTime from, OffsetDateTime to, int page, int size) {
        Map<String, Object> args = new HashMap<>();
        args.put("helper", id); args.put("from", from); args.put("to", to);
        args.put("limit", size); args.put("offset", (long) page * size);
        EarningsTotals totals = named.queryForObject("""
                SELECT count(*) AS jobs,COALESCE(sum(br.subtotal_amount),0) AS subtotal,
                COALESCE(sum(br.commission_amount),0) AS commission,
                count(*) FILTER (WHERE br.commission_amount>br.subtotal_amount) AS invalid
                """ + EARNINGS_FROM, args, (r, n) -> {
            if (r.getLong("invalid") > 0) throw new ApiException(HttpStatus.CONFLICT,
                    "EARNINGS_DATA_INCONSISTENT", "Stored billing records require review");
            BigDecimal subtotal = r.getBigDecimal("subtotal").setScale(2);
            BigDecimal commission = r.getBigDecimal("commission").setScale(2);
            // No payment query or inferred settlement: schema has no verified webhook provenance.
            return new EarningsTotals(r.getLong("jobs"), unbilledCompleted(id), subtotal, commission,
                    subtotal.subtract(commission), null, null, false);
        });
        List<Earning> content = named.query("""
                SELECT b.id,c.name,b.status::text,br.actual_minutes,br.billable_minutes,
                br.subtotal_amount,br.commission_amount,br.calculated_at
                """ + EARNINGS_FROM + " ORDER BY br.calculated_at DESC,b.id DESC LIMIT :limit OFFSET :offset",
                args, (r, n) -> new Earning(r.getLong(1), r.getString(2), r.getString(3), r.getInt(4), r.getInt(5),
                        r.getBigDecimal(6), r.getBigDecimal(7), r.getBigDecimal(6).subtract(r.getBigDecimal(7)),
                        r.getObject(8, OffsetDateTime.class)));
        return new EarningsPage(content, page, size, totals.billedJobs(),
                (totals.billedJobs() + size - 1) / size, "BILL_CALCULATED_AT_UTC", totals);
    }

    private long unbilledCompleted(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM bookings b WHERE b.helper_id=? AND " + COMPLETED
                + " AND NOT EXISTS (SELECT 1 FROM billing_records br WHERE br.booking_id=b.id)", Long.class, id);
    }
}
