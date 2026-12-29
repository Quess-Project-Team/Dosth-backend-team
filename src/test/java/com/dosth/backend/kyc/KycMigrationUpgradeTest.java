package com.dosth.backend.kyc;
import java.util.UUID;
import java.util.List;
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

    @Test void upgradesPopulatedV28WithoutChangingExistingHelperKycOrProfileData(){
        String original=environment.getProperty("spring.datasource.url");
        String schema="kyc_photo_upgrade_"+UUID.randomUUID().toString().replace("-","");
        String url=original.contains("currentSchema=")
            ?original.replaceAll("currentSchema=[^&]+","currentSchema="+schema+",public")
            :original+(original.contains("?")?"&":"?")+"currentSchema="+schema+",public";
        var ds=new DriverManagerDataSource(url,environment.getProperty("spring.datasource.username"),environment.getProperty("spring.datasource.password"));
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target("28").load().migrate();
        var jdbc=new JdbcTemplate(ds);
        long id=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?, 'HELPER') RETURNING id",Long.class,
            "kyc29-"+UUID.randomUUID().toString().substring(0,12));
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name,photo_object_key) VALUES (?,?,'helpers/legacy/photo.png')",id,"Synthetic Helper");
        jdbc.update("""
            INSERT INTO helper_kyc_applications(helper_id,full_legal_name,status,version,submission_number,submitted_at)
            VALUES (?,?,'SUBMITTED',4,1,now())
            """,id,"Synthetic Legal Name");
        for(String type:List.of("GOVERNMENT_ID_FRONT","GOVERNMENT_ID_BACK","ADDRESS_PROOF","SELFIE_WITH_ID")){
            jdbc.update("""
                INSERT INTO kyc_documents(helper_id,document_type,object_key,original_filename,media_type,size_bytes,
                    sha256,uploaded_at,revision,is_current,status)
                VALUES (?,?,?,?, 'image/png', 8, ?, now(), 1, true, 'PENDING_APPROVAL')
                """,id,type,"helpers/"+id+"/"+type.toLowerCase(java.util.Locale.ROOT)+"/legacy.png",
                "legacy.png","a".repeat(64));
        }

        var flyway=Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target("29").load();
        var migration=flyway.migrate();

        assertThat(migration.migrationsExecuted).isEqualTo(1);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("29");
        assertThat(jdbc.queryForObject("SELECT profile_photo_required FROM helper_kyc_applications WHERE helper_id=?",Boolean.class,id)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM helper_kyc_applications WHERE helper_id=?",String.class,id)).isEqualTo("SUBMITTED");
        assertThat(jdbc.queryForObject("SELECT photo_object_key FROM helper_profiles WHERE user_id=?",String.class,id)).isEqualTo("helpers/legacy/photo.png");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kyc_documents WHERE helper_id=? AND is_current",Long.class,id)).isEqualTo(4);
        jdbc.update("""
            INSERT INTO kyc_documents(helper_id,document_type,object_key,original_filename,media_type,size_bytes,
                sha256,uploaded_at,revision,is_current,status)
            VALUES (?,'PROFILE_PHOTO',?,'portrait.png','image/png',8,?,now(),1,true,'PENDING_APPROVAL')
            """,id,"helpers/"+id+"/profile-photo/new.png","b".repeat(64));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kyc_documents WHERE helper_id=? AND document_type='PROFILE_PHOTO'",Long.class,id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT convalidated FROM pg_constraint WHERE conname=? AND conrelid=to_regclass(?)",
            Boolean.class,"chk_current_kyc_metadata",schema+".kyc_documents")).isTrue();
    }
}
