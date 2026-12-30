package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DOSTH_HELPER_MOBILE_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class DirectScheduledMigrationUpgradeTest {
    @Autowired
    Environment environment;

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        String url = System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if (url == null || !url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")) {
            throw new IllegalStateException("Dedicated test database required");
        }
        String contextSchema = "direct_sched_ctx_" + UUID.randomUUID().toString().replace("-", "");
        registry.add("spring.datasource.url", () -> url + "?currentSchema=" + contextSchema + ",public");
        registry.add("spring.flyway.schemas", () -> contextSchema);
        registry.add("spring.flyway.default-schema", () -> contextSchema);
        registry.add("spring.flyway.init-sqls", () -> java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        registry.add("helper.workflows.enabled", () -> false);
    }

    private DriverManagerDataSource data(String schema) {
        String original = environment.getRequiredProperty("spring.datasource.url");
        String url = original.contains("currentSchema=")
                ? original.replaceAll("currentSchema=[^&]+", "currentSchema=" + schema + ",public")
                : original + (original.contains("?") ? "&" : "?") + "currentSchema=" + schema + ",public";
        return new DriverManagerDataSource(url,
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
    }

    @Test
    void upgradesFromV34AndAllowsScheduledFallbackQuotesWhileBlockingNonHourlyFallback() {
        String schema = "direct_sched_up_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = data(schema);
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration").target("34").load().migrate();
        JdbcTemplate db = new JdbcTemplate(ds);

        long customer = db.queryForObject(
                "INSERT INTO users(phone,role) VALUES (?,'CUSTOMER') RETURNING id",
                Long.class, "+9198" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        String validBreakdown = "{\"currency\":\"INR\",\"subtotalMinor\":30000,\"feeMinor\":600,\"taxMinor\":108,\"discountMinor\":0,\"totalMinor\":30708,\"lineItems\":[]}";
        UUID instantDirectFallback = UUID.randomUUID();
        db.update("""
                INSERT INTO dynamic_booking_quotes(
                    id,customer_id,configuration_id,revision_id,pricing_source,pricing_model,booking_mode,
                    context_snapshot,configuration_snapshot,rate_snapshot,breakdown,created_at,expires_at)
                VALUES (?,?,NULL,NULL,'CATEGORY_RATE_FALLBACK','HOURLY','INSTANT',
                    '{"assignmentMode":"DIRECT","selectedHelperId":10}'::jsonb,'{}'::jsonb,'{}'::jsonb,?::jsonb,
                    now(),now()+interval '5 minutes')
                """, instantDirectFallback, customer, validBreakdown);

        Flyway finalChain = Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration").load();
        assertThat(finalChain.migrate().migrationsExecuted).isGreaterThanOrEqualTo(1);
        finalChain.validate();
        assertThat(db.queryForObject("SELECT pricing_source FROM dynamic_booking_quotes WHERE id=?",
                String.class, instantDirectFallback)).isEqualTo("CATEGORY_RATE_FALLBACK");

        UUID scheduledDirectFallback = UUID.randomUUID();
        db.update("""
                INSERT INTO dynamic_booking_quotes(
                    id,customer_id,configuration_id,revision_id,pricing_source,pricing_model,booking_mode,
                    context_snapshot,configuration_snapshot,rate_snapshot,breakdown,created_at,expires_at)
                VALUES (?,?,NULL,NULL,'CATEGORY_RATE_FALLBACK','HOURLY','SCHEDULED',
                    '{"assignmentMode":"DIRECT","selectedHelperId":10}'::jsonb,'{}'::jsonb,'{}'::jsonb,?::jsonb,
                    now(),now()+interval '5 minutes')
                """, scheduledDirectFallback, customer, validBreakdown);
        assertThat(db.queryForObject("SELECT booking_mode FROM dynamic_booking_quotes WHERE id=?",
                String.class, scheduledDirectFallback)).isEqualTo("SCHEDULED");

        for (String model : java.util.List.of("FIXED", "QUANTITY", "PACKAGE")) {
            assertThatThrownBy(() -> db.update("""
                    INSERT INTO dynamic_booking_quotes(
                        id,customer_id,configuration_id,revision_id,pricing_source,pricing_model,booking_mode,
                        context_snapshot,configuration_snapshot,rate_snapshot,breakdown,created_at,expires_at)
                    VALUES (?,?,NULL,NULL,'CATEGORY_RATE_FALLBACK',?,'SCHEDULED',
                        '{"assignmentMode":"DIRECT","selectedHelperId":10}'::jsonb,'{}'::jsonb,'{}'::jsonb,?::jsonb,
                        now(),now()+interval '5 minutes')
                    """, UUID.randomUUID(), customer, model, validBreakdown))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }
}
