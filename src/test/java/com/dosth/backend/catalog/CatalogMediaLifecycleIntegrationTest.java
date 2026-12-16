package com.dosth.backend.catalog;

import com.dosth.backend.catalog.media.*;
import com.dosth.backend.service.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CatalogMediaLifecycleIntegrationTest extends CatalogApiTestSupport {
    @Autowired CatalogMediaService media; @Autowired CatalogStorageProperties limits;
    @Autowired CatalogOrphanReconciler cleanup; @Autowired AdminCategoryService categories;
    @MockitoSpyBean AdminAuditLogService audit;
    @MockitoSpyBean CatalogImageStore store;
    @BeforeEach void resetScan(){cleanup.close();limits.setReconciliationBatchSize(100);}
    private Path blob(String key){return Path.of(limits.getRoot()).resolve(key);}
    private void age(String key) throws Exception {Files.setLastModifiedTime(blob(key),FileTime.from(Instant.now().minusSeconds(3600)));}
    @Test void rollbackKeepsPreviousReferenceAndCleanupRemovesOnlyUnreferencedBytes() throws Exception {
        long id=category(true);media.replaceCategory(admin,id,CatalogImageFixtures.image(1));
        String original=db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id);age(original);
        Set<Path> before;try(var paths=Files.list(Path.of(limits.getRoot()).resolve("categories"))){before=new HashSet<>(paths.toList());}
        doThrow(new IllegalStateException("Synthetic audit failure")).when(audit).logAction(eq(admin),eq("CATALOG_IMAGE_REPLACED"),eq("categories"),eq(id),anyMap());
        assertThatThrownBy(()->media.replaceCategory(admin,id,CatalogImageFixtures.image(2))).isInstanceOf(IllegalStateException.class);
        assertThat(db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id)).isEqualTo(original);
        List<Path> orphans;try(var paths=Files.list(Path.of(limits.getRoot()).resolve("categories"))){orphans=paths.filter(p->!before.contains(p)).toList();}
        assertThat(orphans).hasSize(1);for(Path p:orphans)Files.setLastModifiedTime(p,FileTime.from(Instant.now().minusSeconds(3600)));
        cleanup.reconcile();assertThat(Files.exists(blob(original))).isTrue();
        assertThat(Files.exists(orphans.getFirst())).isFalse();
    }
    @Test void concurrentReplacementsHaveOneLiveReferenceAndRecoverableOrphans() throws Exception {
        long id=category(true);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{for(var result:pool.invokeAll(List.<Callable<CatalogMediaService.Upload>>of(()->media.replaceCategory(admin,id,CatalogImageFixtures.image(3)),()->media.replaceCategory(admin,id,CatalogImageFixtures.image(4)))))result.get();}
        finally{pool.shutdownNow();}
        String live=db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id);
        try(var paths=Files.list(Path.of(limits.getRoot()).resolve("categories"))){for(Path p:paths.toList())Files.setLastModifiedTime(p,FileTime.from(Instant.now().minusSeconds(3600)));}
        cleanup.reconcile();assertThat(Files.exists(blob(live))).isTrue();assertThat(media.publishedCategory(id,null).bytes()).isNotEmpty();
    }
    @Test void deletedCategoryImagesAreEventuallyReconciledAndTaskMembershipIsProtected() throws Exception {
        long id=category(true);media.replaceCategory(admin,id,CatalogImageFixtures.image(5));
        String key=db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id);age(key);
        categories.deleteCategory(admin,id);cleanup.reconcile();assertThat(Files.exists(blob(key))).isFalse();
        long parent=category(false),task=task(parent,false),other=category(true);
        assertThatThrownBy(()->media.replaceTask(admin,other,task,CatalogImageFixtures.image(6))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
        assertThat(db.queryForObject("SELECT image_object_key IS NULL FROM tasks WHERE id=?",Boolean.class,task)).isTrue();
    }
    @Test void reconciliationCannotRaceAnInFlightTransactionAndIsBounded() throws Exception {
        long id=category(true);var entered=new CountDownLatch(1);var proceed=new CountDownLatch(1);
        doAnswer(invocation->{entered.countDown();if(!proceed.await(2,TimeUnit.SECONDS))throw new IllegalStateException("Synthetic timeout");return invocation.callRealMethod();})
                .when(audit).logAction(eq(admin),eq("CATALOG_IMAGE_REPLACED"),eq("categories"),eq(id),anyMap());
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            var upload=pool.submit(()->media.replaceCategory(admin,id,CatalogImageFixtures.image(7)));
            assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            var gc=pool.submit(()->cleanup.reconcile());proceed.countDown();upload.get();gc.get();
            String live=db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id);assertThat(Files.exists(blob(live))).isTrue();
            limits.setReconciliationBatchSize(1);assertThat(cleanup.reconcile()).isLessThanOrEqualTo(1);
        }finally{proceed.countDown();pool.shutdownNow();limits.setReconciliationBatchSize(100);}
    }
    @Test void filesystemWriteFailureCannotChangeTheCurrentImageReference() {
        long id=category(true);media.replaceCategory(admin,id,CatalogImageFixtures.image(8));
        String key=db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id);
        doThrow(CatalogImageStore.unavailable()).when(store).write(any(),eq(CatalogImageStore.Kind.CATEGORY),any());
        assertThatThrownBy(()->media.replaceCategory(admin,id,CatalogImageFixtures.image(9))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
        assertThat(db.queryForObject("SELECT image_object_key FROM categories WHERE id=?",String.class,id)).isEqualTo(key);
        assertThat(Files.exists(blob(key))).isTrue();
    }
}
