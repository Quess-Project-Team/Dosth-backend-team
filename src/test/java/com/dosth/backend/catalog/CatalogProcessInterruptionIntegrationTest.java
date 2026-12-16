package com.dosth.backend.catalog;

import com.dosth.backend.catalog.media.*;
import com.dosth.backend.config.KycStorageProperties;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;

class CatalogProcessInterruptionIntegrationTest extends CatalogApiTestSupport {
    @Autowired CatalogStorageProperties limits;@Autowired KycStorageProperties kyc;@Autowired CatalogOrphanReconciler cleanup;@Autowired CatalogMediaService media;
    @Test void killedWriterReleasesCrossProcessLockAndLeavesARecoverableUnreferencedBlob() throws Exception {
        String javaBinary=Path.of(System.getProperty("java.home"),"bin","java").toString();
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        var child=new ProcessBuilder(javaBinary,"-Xmx128m","-cp",cp,CatalogCrashWriter.class.getName(),limits.getRoot(),kyc.getRoot()).redirectErrorStream(true).start();
        assertThat(child.waitFor(30,TimeUnit.SECONDS)).isTrue();assertThat(child.exitValue()).isZero();
        String output=new String(child.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        String key=output.lines().filter(line->line.matches("categories/[0-9a-f]{32}\\.png")).findFirst().orElseThrow();
        Path file=Path.of(limits.getRoot()).resolve(key);assertThat(Files.exists(file)).isTrue();
        Files.setLastModifiedTime(file,FileTime.from(Instant.now().minusSeconds(3600)));
        cleanup.close();cleanup.reconcile();assertThat(Files.exists(file)).isFalse();
    }
    @Test void boundedScanAdvancesPastReferencedFilesRatherThanStarvingLaterOrphans() throws Exception {
        var keys=new ArrayList<String>();
        for(int i=0;i<4;i++){long id=category(true);media.replaceCategory(admin,id,CatalogImageFixtures.image(20+i));keys.add(db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id));}
        String orphan=keys.getLast();long owner=db.queryForObject("SELECT id FROM categories WHERE image_object_key=?",Long.class,orphan);media.removeCategory(admin,owner);
        for(String key:keys)Files.setLastModifiedTime(Path.of(limits.getRoot()).resolve(key),FileTime.from(Instant.now().minusSeconds(3600)));
        cleanup.close();limits.setReconciliationBatchSize(1);
        try{for(int i=0;i<128&&Files.exists(Path.of(limits.getRoot()).resolve(orphan));i++)cleanup.reconcile();}
        finally{limits.setReconciliationBatchSize(100);cleanup.close();}
        assertThat(Files.exists(Path.of(limits.getRoot()).resolve(orphan))).isFalse();
        for(String key:keys.subList(0,3))assertThat(Files.exists(Path.of(limits.getRoot()).resolve(key))).isTrue();
    }
}
