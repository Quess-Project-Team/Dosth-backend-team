package com.dosth.backend.catalog;

import java.nio.file.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class CatalogSchemaMigrationTest {
    private String schema() { return "catalog_schema_" + UUID.randomUUID().toString().replace("-", ""); }
    private DriverManagerDataSource data(String schema) {
        return new DriverManagerDataSource(System.getenv("DOSTH_HELPER_MOBILE_TEST_URL") + "?currentSchema=" + schema + ",public",
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"));
    }
    private Flyway flyway(String schema, String location, String target) {
        var config = Flyway.configure().dataSource(data(schema)).schemas(schema).defaultSchema(schema).locations(location);
        if (target != null) config.target(target);
        return config.load();
    }
    @Test void cleanInitializationEnforcesMetadataAndOrderingConstraintsProvisionally() {
        String schema=schema(); flyway(schema,"classpath:db/migration",null).migrate();
        var db=new JdbcTemplate(data(schema));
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
    @Test void upgradePreservesExistingCatalogAndBookingIdentityProvisionally() {
        String schema=schema();flyway(schema,"classpath:db/migration","16").migrate();var db=new JdbcTemplate(data(schema));
        long category=db.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"Upgrade "+UUID.randomUUID());
        long task=db.queryForObject("INSERT INTO tasks(category_id,name) VALUES (?,'Preserved task') RETURNING id",Long.class,category);
        long user=db.queryForObject("INSERT INTO users(phone,role) VALUES (?,'CUSTOMER') RETURNING id",Long.class,"schema-"+UUID.randomUUID().toString().substring(0,12));
        long booking=db.queryForObject("""
            INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,'INSTANT','SEARCHING','Isolated schema fixture',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
            """,Long.class,user,category);
        flyway(schema,"classpath:db/migration",null).migrate();
        assertThat(db.queryForObject("SELECT category_id FROM bookings WHERE id=?",Long.class,booking)).isEqualTo(category);
        assertThat(db.queryForObject("SELECT category_id FROM tasks WHERE id=?",Long.class,task)).isEqualTo(category);
        assertThat(db.queryForObject("SELECT display_order FROM tasks WHERE id=?",Integer.class,task)).isZero();
        assertThat(db.queryForObject("SELECT image_sha256 IS NULL FROM categories WHERE id=?",Boolean.class,category)).isTrue();
    }
    @Test void productionSequenceRefusesV18WhenRealV17IsAbsent() throws Exception {
        Path isolated=Files.createTempDirectory("catalog-no-v17-");
        try(var paths=Files.list(Path.of("src/main/resources/db/migration"))) {
            for(Path path:paths.filter(p->p.getFileName().toString().endsWith(".sql")).toList())Files.copy(path,isolated.resolve(path.getFileName()));
        }
        String schema=schema();
        assertThatThrownBy(()->flyway(schema,"filesystem:"+isolated.toAbsolutePath(),null).migrate())
                .hasStackTraceContaining("CATALOG_V17_PREREQUISITE_REQUIRED");
        assertThat(new JdbcTemplate(data(schema)).queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version='18' AND success",Integer.class)).isZero();
    }
}
