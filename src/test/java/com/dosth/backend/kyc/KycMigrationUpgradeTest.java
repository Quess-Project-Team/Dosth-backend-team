package com.dosth.backend.kyc;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest
class KycMigrationUpgradeTest {
    @Autowired Environment environment;
    @Test void upgradesV3WithoutRewritingLegacyEvidenceOrEquivalentCategories(){
        String original=environment.getProperty("spring.datasource.url");
        String schema="kyc_test_upgrade_"+UUID.randomUUID().toString().replace("-","");
        String url=original.contains("currentSchema=")
            ?original.replaceAll("currentSchema=[^&]+","currentSchema="+schema+",public")
            :original+(original.contains("?")?"&":"?")+"currentSchema="+schema+",public";
        var ds=new DriverManagerDataSource(url,environment.getProperty("spring.datasource.username"),environment.getProperty("spring.datasource.password"));
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target("3").load().migrate();
        var jdbc=new JdbcTemplate(ds);
        long id=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES ('synthetic-upgrade','HELPER') RETURNING id",Long.class);
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name) VALUES (?,'Synthetic Legacy Helper')",id);
        jdbc.update("INSERT INTO kyc_documents(helper_id,document_type,object_key) VALUES (?,'ID','legacy/private-key')",id);
        jdbc.update("INSERT INTO categories(name) VALUES ('Home Cleaning')");
        var result=Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target("5").load().migrate();
        assertThat(result.migrationsExecuted).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT object_key FROM kyc_documents WHERE helper_id=?",String.class,id)).isEqualTo("legacy/private-key");
        assertThat(jdbc.queryForObject("SELECT is_current FROM kyc_documents WHERE helper_id=?",Boolean.class,id)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM categories WHERE name='Cleaning'",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM categories WHERE name IN ('Errands','Handyman','Emergency help')",Long.class)).isEqualTo(3);
    }
}
