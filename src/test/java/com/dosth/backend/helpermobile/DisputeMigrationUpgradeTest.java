package com.dosth.backend.helpermobile;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@EnabledIfEnvironmentVariable(
        named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"
)
class DisputeMigrationUpgradeTest {

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        HelperWorkflowTestMigrations.configureCurrent(
                registry, "dispute_mig_" + UUID.randomUUID().toString().replace("-", "")
        );
    }

    @Autowired
    private Environment environment;

    @Test
    void v26AppliesCleanlyOverExistingAndDuplicateDisputeRowsAndAddsNonUniqueIndex() {
        String baseUrl = environment.getRequiredProperty("spring.datasource.url");
        String schema = "dispute_upg_" + UUID.randomUUID().toString().replace("-", "");
        String url = baseUrl.contains("currentSchema=")
                ? baseUrl.replaceAll("currentSchema=[^&]+", "currentSchema=" + schema + ",public")
                : baseUrl + (baseUrl.contains("?") ? "&" : "?") + "currentSchema=" + schema + ",public";
        var ds = new DriverManagerDataSource(
                url,
                environment.getProperty("spring.datasource.username"),
                environment.getProperty("spring.datasource.password")
        );
        var jdbc = new JdbcTemplate(ds);

        try {
            Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema)
                    .target("25").load().migrate();

            Long customerId = jdbc.queryForObject(
                    "INSERT INTO users (phone, role) VALUES ('+919111100001', 'CUSTOMER') RETURNING id", Long.class
            );
            Long categoryId = jdbc.queryForObject(
                    "INSERT INTO categories (name) VALUES ('V26UpgradeCat') RETURNING id", Long.class
            );
            Long bookingId = jdbc.queryForObject("""
                    INSERT INTO bookings (
                        customer_id, category_id, booking_type, status,
                        address_text, service_location, estimated_hours, hourly_rate_snapshot,
                        minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                    ) VALUES (
                        ?, ?, 'INSTANT', 'COMPLETED',
                        'Upgrade Rd', ST_SetSRID(ST_MakePoint(77.59, 12.97), 4326)::geography,
                        1.0, 200.00, 1.0, 10.00, 200.00
                    ) RETURNING id
                    """, Long.class, customerId, categoryId);

            // Seed legacy rows including two historical OPEN rows for the same (booking_id, raised_by)
            Long legacyId1 = jdbc.queryForObject(
                    "INSERT INTO disputes (booking_id, raised_by, status, reason) VALUES (?, ?, 'OPEN', 'Legacy 1') RETURNING id",
                    Long.class, bookingId, customerId
            );
            Long legacyId2 = jdbc.queryForObject(
                    "INSERT INTO disputes (booking_id, raised_by, status, reason) VALUES (?, ?, 'OPEN', 'Legacy 2') RETURNING id",
                    Long.class, bookingId, customerId
            );

            var result = Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema)
                    .target("26").load().migrate();
            assertThat(result.migrationsExecuted).isEqualTo(1);

            for (Long legacyId : new Long[]{legacyId1, legacyId2}) {
                var row = jdbc.queryForMap(
                        "SELECT category, raised_at_booking_status::text AS raised_status, updated_at FROM disputes WHERE id = ?",
                        legacyId
                );
                assertThat(row.get("category")).isEqualTo("GENERAL");
                assertThat(row.get("raised_status")).isNull();
                assertThat(row.get("updated_at")).isNotNull();
            }

            Boolean isUnique = jdbc.queryForObject("""
                    SELECT i.indisunique
                    FROM pg_index i
                    JOIN pg_class c ON c.oid = i.indexrelid
                    JOIN pg_namespace n ON n.oid = c.relnamespace
                    WHERE n.nspname = ? AND c.relname = 'idx_disputes_booking_reporter_status'
                    """, Boolean.class, schema);
            assertThat(isUnique).isFalse();

            // Check constraint enforces allowed category values
            assertThatThrownBy(() -> jdbc.update(
                    "INSERT INTO disputes (booking_id, raised_by, status, category, reason) VALUES (?, ?, 'OPEN', 'INVALID', 'Test')",
                    bookingId, customerId
            )).isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }
}
