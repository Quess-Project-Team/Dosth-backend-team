package com.dosth.backend.kyc;

import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Transactional
class KycPersistenceIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired KycApplicationRepository applications;
    @Autowired KycReviewRepository reviews;
    @Test void persistsDraftAndExactSubmissionManifest() {
        long id=helper();
        var app=applications.lockOrCreate(id);
        assertThat(app.status()).isEqualTo(KycApplicationStatus.DRAFT);
        assertThat(app.version()).isZero();
        applications.touch(id);
        assertThat(applications.find(id).orElseThrow().version()).isEqualTo(1);
        reviews.snapshot(id,1,Map.of("full_legal_name","Synthetic Person"),List.of(),
            List.of(Map.of("document_id",42,"revision",1)));
        assertThat(reviews.snapshots(id)).hasSize(1);
    }
    @Test void legacyDocumentsRemainUntouchedAndOutsideNewCurrentSlots() {
        long id=helper();
        jdbc.update("INSERT INTO kyc_documents(helper_id,document_type,object_key) VALUES (?,'ID','legacy/key')",id);
        assertThat(jdbc.queryForObject("SELECT is_current FROM kyc_documents WHERE helper_id=?",Boolean.class,id)).isFalse();
        assertThat(jdbc.queryForObject("SELECT revision FROM kyc_documents WHERE helper_id=?",Integer.class,id)).isZero();
    }
    private long helper() {
        long id=jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,'HELPER') RETURNING id",Long.class,"test-"+UUID.randomUUID().toString().substring(0,12));
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name) VALUES (?,'Synthetic Helper')",id);
        return id;
    }
}
