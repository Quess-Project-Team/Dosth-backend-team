package com.dosth.backend.kyc;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.repository.KycDocumentRepository;
import com.dosth.backend.service.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest
class KycFailureRecoveryIntegrationTest {
    @Autowired JdbcTemplate jdbc;@Autowired KycDocumentService service;@Autowired KycFileCleanupService cleanup;
    @MockitoSpyBean KycDocumentRepository repository;
    @MockitoSpyBean LocalKycDocumentStorage storage;
    @Test void metadataFailureRollsBackAndRemovesTheNewFile(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");
        doThrow(new DataAccessResourceFailureException("Synthetic failure")).when(repository).insert(eq(id),any(),anyString(),anyString(),anyString(),anyLong(),anyString(),anyInt(),nullable(Long.class));
        assertThatThrownBy(()->service.upload(KycFixtures.auth(id,"HELPER"),KycDocumentType.ADDRESS_PROOF,0,LocalKycDocumentStorageTest.image())).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(repository.current(id)).isEmpty();
        String key=jdbc.queryForObject("SELECT object_key FROM kyc_file_cleanup WHERE object_key LIKE ?",String.class,"helpers/"+id+"/%");
        assertThat(storage.usable(key,1,"none")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_kyc_applications WHERE helper_id=?",Long.class,id)).isZero();
    }
    @Test void filesystemFailureNeverCreatesActiveMetadata(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");doThrow(KycException.unavailable()).when(storage).write(anyString(),any(byte[].class));
        assertThatThrownBy(()->service.upload(KycFixtures.auth(id,"HELPER"),KycDocumentType.ADDRESS_PROOF,0,LocalKycDocumentStorageTest.image())).isInstanceOf(KycException.class);
        assertThat(repository.current(id)).isEmpty();
    }
    @Test void failedDeletionRetriesAndPreservesMetadata(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");var auth=KycFixtures.auth(id,"HELPER");
        var uploaded=service.upload(auth,KycDocumentType.ADDRESS_PROOF,0,LocalKycDocumentStorageTest.image());
        String key=repository.find(id,uploaded.documentId()).orElseThrow().objectKey();
        service.delete(auth,uploaded.documentId(),uploaded.applicationVersion());
        // The retry scenario requires a due entry, independent of JVM/DB clock precision or skew.
        jdbc.update("UPDATE kyc_file_cleanup SET available_at=now()-interval '1 second' WHERE object_key=?",key);
        assertThat(jdbc.queryForObject("SELECT available_at<=now() FROM kyc_file_cleanup WHERE object_key=?",Boolean.class,key)).isTrue();
        doThrow(KycException.unavailable()).when(storage).delete(key);
        cleanup.cleanup();
        assertThat(jdbc.queryForObject("SELECT attempts FROM kyc_file_cleanup WHERE object_key=?",Integer.class,key)).isEqualTo(1);
        reset(storage);
        jdbc.update("UPDATE kyc_file_cleanup SET available_at=now() WHERE object_key=?",key);cleanup.cleanup();
        assertThat(repository.find(id,uploaded.documentId()).orElseThrow().filePurgedAt()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kyc_documents WHERE id=?",Long.class,uploaded.documentId())).isEqualTo(1);
    }
}
