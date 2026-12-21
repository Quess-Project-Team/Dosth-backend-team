package com.dosth.backend.helpermobile;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class BookingLifecycleMigrationUpgradeTest {
    @org.springframework.test.context.DynamicPropertySource
    static void isolated(org.springframework.test.context.DynamicPropertyRegistry registry) {
        HelperWorkflowTestMigrations.configure(registry, "p8_migration_" + UUID.randomUUID().toString().replace("-", ""));
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");
        registry.add("spring.flyway.init-sqls", () -> java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
    }
    @Autowired Environment environment;
    @Test void upgradesExistingV12RowsThroughEachLifecycleMigrationWithoutChangingAppliedChecksums(){
        String original=environment.getProperty("spring.datasource.url");
        assertThat(original).matches("jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+.*");
        String schema="booking_upgrade_"+UUID.randomUUID().toString().replace("-","");
        String url=original.contains("currentSchema=")?original.replaceAll("currentSchema=[^&]+","currentSchema="+schema+",public")
                :original+(original.contains("?")?"&":"?")+"currentSchema="+schema+",public";
        var ds=new DriverManagerDataSource(url,environment.getProperty("spring.datasource.username"),environment.getProperty("spring.datasource.password"));
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target("12").load().migrate();
        var jdbc=new JdbcTemplate(ds);
        long customer=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES ('synthetic-upgrade-c','CUSTOMER') RETURNING id",Long.class);
        long helper=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES ('synthetic-upgrade-h','HELPER') RETURNING id",Long.class);
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Upgrade Helper','APPROVED')",helper);
        long category=jdbc.queryForObject("INSERT INTO categories(name) VALUES ('Synthetic Upgrade') RETURNING id",Long.class);
        long booking=jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,?,'INSTANT','COMPLETED','Synthetic Upgrade',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
            """,Long.class,customer,helper,category);
        jdbc.update("INSERT INTO payments(booking_id,gateway,gateway_order_id,amount,currency,status) VALUES (?,'mock','order_legacy_upgrade',300,'INR','CREATED')",booking);
        jdbc.update("INSERT INTO job_sessions(booking_id,start_otp_hash,otp_expires_at,otp_attempt_count) VALUES (?,'synthetic-one-way-verifier',now()+interval '5 minutes',2)",booking);
        jdbc.update("INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at) VALUES (?,1,1000,'EXPIRED',now())",booking);
        var checksums=jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank");
        for(int version=13;version<=15;version++){
            var applied=jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank");
            assertThat(Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target(Integer.toString(version)).load().migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE version::int<? ORDER BY installed_rank",version)).isEqualTo(applied);
            assertThat(jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE version::int<=12 ORDER BY installed_rank")).isEqualTo(checksums);
            assertThat(jdbc.queryForObject("SELECT gateway_order_id FROM payments WHERE booking_id=?",String.class,booking)).isEqualTo("order_legacy_upgrade");
            assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("COMPLETED");
        }
        assertThat(jdbc.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?",Integer.class,booking)).isZero();
        assertThat(jdbc.queryForObject("SELECT otp_issue_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isZero();
        assertThat(jdbc.queryForObject("SELECT fanout_complete FROM helper_dispatch_attempts WHERE booking_id=?",Boolean.class,booking)).isTrue();
    }
    @Test void initializesFreshSchemaAndValidatesWithoutRepair() throws Exception {
        String original=environment.getRequiredProperty("spring.datasource.url");
        assertThat(original).matches("jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+.*");
        String schema="booking_fresh_"+UUID.randomUUID().toString().replace("-","");
        String url=original.contains("currentSchema=")?original.replaceAll("currentSchema=[^&]+","currentSchema="+schema+",public")
                :original+(original.contains("?")?"&":"?")+"currentSchema="+schema+",public";
        var ds=new DriverManagerDataSource(url,environment.getProperty("spring.datasource.username"),environment.getProperty("spring.datasource.password"));
        var flyway=Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).load();
        // Count derived dynamically from classpath:db/migration/V*__*.sql migration files.
        int expectedMigrationCount=expectedMigrationVersions().size();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(expectedMigrationCount);
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        var jdbc=new JdbcTemplate(ds);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success AND version IN ('13','14','15')",Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND table_name='job_sessions' AND column_name IN ('otp_last_issued_at','otp_issue_window_started_at','otp_issue_count')",Integer.class,schema)).isEqualTo(3);
    }

    @Test void upgradesV23BookingRowsToV24WithoutChangingAutomaticAssignmentDefaults() {
        String original=environment.getRequiredProperty("spring.datasource.url");
        String schema="direct_booking_v23_"+UUID.randomUUID().toString().replace("-","");
        String url=original.contains("currentSchema=")?original.replaceAll("currentSchema=[^&]+","currentSchema="+schema+",public")
                :original+(original.contains("?")?"&":"?")+"currentSchema="+schema+",public";
        var ds=new DriverManagerDataSource(url,environment.getProperty("spring.datasource.username"),environment.getProperty("spring.datasource.password"));
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target("23").load().migrate();
        var jdbc=new JdbcTemplate(ds);
        long customer=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES ('synthetic-v23-c','CUSTOMER') RETURNING id",Long.class);
        long helper=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES ('synthetic-v23-h','HELPER') RETURNING id",Long.class);
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic V23 Helper','APPROVED')",helper);
        long category=jdbc.queryForObject("INSERT INTO categories(name) VALUES ('Synthetic V23 Category') RETURNING id",Long.class);
        long booking=jdbc.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,NULL,?,'INSTANT','SEARCHING','Synthetic V23',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300)
                RETURNING id
                """,Long.class,customer,category);
        var v23=jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE version='23'");
        var result=Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).load().migrate();
        assertThat(result.migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE version='23'")).isEqualTo(v23);
        assertThat(jdbc.queryForObject("SELECT assignment_mode FROM bookings WHERE id=?",String.class,booking)).isEqualTo("AUTOMATIC");
        assertThat(jdbc.queryForObject("SELECT selected_helper_id FROM bookings WHERE id=?",Long.class,booking)).isNull();
        assertThatThrownBy(()->jdbc.update("UPDATE bookings SET assignment_mode='DIRECT' WHERE id=?",booking))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        jdbc.update("UPDATE bookings SET assignment_mode='DIRECT',selected_helper_id=? WHERE id=?",helper,booking);
        assertThat(jdbc.queryForObject("SELECT helper_id FROM bookings WHERE id=?",Long.class,booking)).isNull();
        assertThat(jdbc.queryForObject("SELECT selected_helper_id FROM bookings WHERE id=?",Long.class,booking)).isEqualTo(helper);
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).load().validate();
    }

    private static List<String> expectedMigrationVersions() throws Exception {
        Resource[] resources=new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*__*.sql");
        return Arrays.stream(resources)
                .map(Resource::getFilename)
                .filter(Objects::nonNull)
                .filter(name->name.startsWith("V")&&name.contains("__"))
                .map(name->name.substring(1,name.indexOf("__")).replace('_','.'))
                .map(MigrationVersion::fromVersion)
                .distinct()
                .sorted()
                .map(MigrationVersion::getVersion)
                .toList();
    }
}
