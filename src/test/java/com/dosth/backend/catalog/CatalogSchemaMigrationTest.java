package com.dosth.backend.catalog;

import java.nio.file.*;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class CatalogSchemaMigrationTest {
    @Autowired Environment environment;
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry) {
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))
            throw new IllegalStateException("Dedicated catalog test database required");
        String contextSchema="catalog_context_"+UUID.randomUUID().toString().replace("-", "");
        registry.add("spring.datasource.url",()->url+"?currentSchema="+contextSchema+",public");
        registry.add("spring.flyway.schemas",()->contextSchema);
        registry.add("spring.flyway.default-schema",()->contextSchema);
        registry.add("spring.flyway.init-sqls",()->java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        registry.add("helper.workflows.enabled",()->false);
    }
    private String schema() { return "catalog_schema_" + UUID.randomUUID().toString().replace("-", ""); }
    private DriverManagerDataSource data(String schema) {
        String original=environment.getRequiredProperty("spring.datasource.url");
        assertThat(original).matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+(?:\\?.*)?");
        String url=original.contains("currentSchema=")?original.replaceAll("currentSchema=[^&]+","currentSchema="+schema+",public")
                :original+(original.contains("?")?"&":"?")+"currentSchema="+schema+",public";
        return new DriverManagerDataSource(url,environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
    }
    private Flyway flyway(String schema, String location, String target) {
        var config = Flyway.configure().dataSource(data(schema)).schemas(schema).defaultSchema(schema).locations(location);
        if (target != null) config.target(target);
        return config.load();
    }
    @Test void cleanInitializationEnforcesMetadataAndOrderingConstraints() throws Exception {
        String schema=schema(); var chain=flyway(schema,"classpath:db/migration",null);
        // Expected versions and count derived dynamically from classpath:db/migration/V*__*.sql.
        List<String> expectedVersions=expectedMigrationVersions();
        assertThat(chain.migrate().migrationsExecuted).isEqualTo(expectedVersions.size()); chain.validate();
        assertThat(chain.migrate().migrationsExecuted).isZero();
        var db=new JdbcTemplate(data(schema));
        assertThat(db.queryForList("SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank",String.class)).containsExactlyElementsOf(expectedVersions);
        assertThat(db.queryForObject("SELECT count(*) FROM legal_documents",Integer.class)).isEqualTo(4);
        System.out.println("REAL_MIGRATION_CHECKSUMS="+db.queryForList("SELECT version,script,checksum FROM flyway_schema_history WHERE version IN ('17','18') AND success ORDER BY installed_rank"));
        long category=db.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"Catalog "+UUID.randomUUID());
        assertThat(db.queryForObject("SELECT display_order FROM categories WHERE id=?",Integer.class,category)).isZero();
        assertThatThrownBy(()->db.update("UPDATE categories SET display_order=-1 WHERE id=?",category)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->db.update("UPDATE categories SET image_object_key='incomplete' WHERE id=?",category)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->db.update("UPDATE categories SET image_object_key='categories/a.png',image_media_type='image/png',image_size_bytes=0,image_sha256=? WHERE id=?","a".repeat(64),category)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->db.update("UPDATE categories SET image_object_key='categories/a.png',image_media_type='image/png',image_size_bytes=1,image_sha256=? WHERE id=?","z".repeat(64),category)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        db.update("UPDATE categories SET image_object_key='categories/a.png',image_media_type='image/png',image_size_bytes=1,image_sha256=? WHERE id=?","a".repeat(64),category);
        long task=db.queryForObject("INSERT INTO tasks(category_id,name) VALUES (?,'Synthetic task') RETURNING id",Long.class,category);
        assertThatThrownBy(()->db.update("UPDATE tasks SET display_order=-1 WHERE id=?",task)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->db.update("UPDATE tasks SET image_sha256=? WHERE id=?","a".repeat(64),task)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void upgradePreservesExistingCatalogAndBookingIdentity() throws Exception {
        String schema=schema();flyway(schema,"classpath:db/migration","16").migrate();var db=new JdbcTemplate(data(schema));
        long category=db.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"Upgrade "+UUID.randomUUID());
        long task=db.queryForObject("INSERT INTO tasks(category_id,name) VALUES (?,'Preserved task') RETURNING id",Long.class,category);
        long user=db.queryForObject("INSERT INTO users(phone,role) VALUES (?,'CUSTOMER') RETURNING id",Long.class,"schema-"+UUID.randomUUID().toString().substring(0,12));
        long booking=db.queryForObject("""
            INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,'INSTANT','SEARCHING','Isolated schema fixture',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
            """,Long.class,user,category);
        assertThat(flyway(schema,"classpath:db/migration","17").migrate().migrationsExecuted).isEqualTo(1);
        db.update("UPDATE legal_documents SET content='Preserved legal content',version=2 WHERE audience='CUSTOMER' AND doc_type='TERMS'");
        var legal=db.queryForList("SELECT * FROM legal_documents ORDER BY id");
        var priorChecksums=db.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank");
        var finalChain=flyway(schema,"classpath:db/migration",null);
        // Expected remaining migration count after V17 derived dynamically from classpath:db/migration/V*__*.sql.
        long remainingAfterV17=expectedMigrationVersions().stream()
                .filter(version->MigrationVersion.fromVersion(version).compareTo(MigrationVersion.fromVersion("17"))>0)
                .count();
        assertThat(finalChain.migrate().migrationsExecuted).isEqualTo((int)remainingAfterV17); finalChain.validate();
        assertThat(db.queryForList("SELECT * FROM legal_documents ORDER BY id")).isEqualTo(legal);
        assertThat(db.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE success AND version::int<=17 ORDER BY installed_rank")).isEqualTo(priorChecksums);
        assertThat(db.queryForObject("SELECT category_id FROM bookings WHERE id=?",Long.class,booking)).isEqualTo(category);
        assertThat(db.queryForObject("SELECT category_id FROM tasks WHERE id=?",Long.class,task)).isEqualTo(category);
        assertThat(db.queryForObject("SELECT display_order FROM tasks WHERE id=?",Integer.class,task)).isZero();
        assertThat(db.queryForObject("SELECT image_sha256 IS NULL FROM categories WHERE id=?",Boolean.class,category)).isTrue();
    }

    @Test void scheduledHourlyFallbackMigrationPreservesInstantQuotesAndRejectsDirectSchedule() {
        String schema=schema();
        flyway(schema,"classpath:db/migration","29").migrate();
        var db=new JdbcTemplate(data(schema));
        long customer=db.queryForObject("INSERT INTO users(phone,role) VALUES (?, 'CUSTOMER') RETURNING id",
                Long.class,"ci"+UUID.randomUUID().toString().replace("-","").substring(0,18));
        insertFallbackQuote(db,customer,UUID.randomUUID(),"INSTANT","HOURLY","{\"assignmentMode\":\"DIRECT\"}");
        assertThatThrownBy(()->insertFallbackQuote(db,customer,UUID.randomUUID(),"SCHEDULED","HOURLY","{\"assignmentMode\":\"AUTOMATIC\"}"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        var upgrade=flyway(schema,"classpath:db/migration","30").migrate();
        assertThat(upgrade.migrationsExecuted).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes WHERE pricing_source='CATEGORY_RATE_FALLBACK' AND booking_mode='INSTANT'",Integer.class)).isEqualTo(1);
        insertFallbackQuote(db,customer,UUID.randomUUID(),"SCHEDULED","HOURLY","{\"assignmentMode\":\"AUTOMATIC\"}");
        assertThatThrownBy(()->insertFallbackQuote(db,customer,UUID.randomUUID(),"SCHEDULED","HOURLY","{\"assignmentMode\":\"DIRECT\"}"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->insertFallbackQuote(db,customer,UUID.randomUUID(),"SCHEDULED","FIXED","{\"assignmentMode\":\"AUTOMATIC\"}"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        flyway(schema,"classpath:db/migration","30").validate();
    }

    private static void insertFallbackQuote(JdbcTemplate db,long customer,UUID id,String bookingMode,
            String pricingModel,String context) {
        db.update("""
                INSERT INTO dynamic_booking_quotes(id,customer_id,configuration_id,revision_id,pricing_source,
                    pricing_model,booking_mode,context_snapshot,configuration_snapshot,rate_snapshot,breakdown,created_at,expires_at)
                VALUES (?,?,NULL,NULL,'CATEGORY_RATE_FALLBACK',?,?,?::jsonb,'{}'::jsonb,'{}'::jsonb,
                    '{\"currency\":\"INR\",\"subtotalMinor\":30000,\"feeMinor\":600,\"taxMinor\":108,\"discountMinor\":0,\"totalMinor\":30708,\"lineItems\":[]}'::jsonb,now(),now()+interval '5 minutes')
                """,id,customer,pricingModel,bookingMode,context);
    }
    @Test void productionSequenceRefusesV18WhenRealV17IsAbsent() throws Exception {
        Path isolated=Files.createTempDirectory("catalog-no-v17-");
        try(var paths=Files.list(Path.of("src/main/resources/db/migration"))) {
            for(Path path:paths.filter(p->p.getFileName().toString().endsWith(".sql")&&!p.getFileName().toString().startsWith("V17__")).toList())Files.copy(path,isolated.resolve(path.getFileName()));
        }
        String schema=schema();
        assertThatThrownBy(()->flyway(schema,"filesystem:"+isolated.toAbsolutePath(),null).migrate())
                .hasStackTraceContaining("CATALOG_V17_PREREQUISITE_REQUIRED");
        assertThat(new JdbcTemplate(data(schema)).queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version='18' AND success",Integer.class)).isZero();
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
