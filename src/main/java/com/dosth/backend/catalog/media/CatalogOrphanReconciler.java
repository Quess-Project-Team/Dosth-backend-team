package com.dosth.backend.catalog.media;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Persistent immutable blobs plus current-reference checks make crash recovery independent of an extra media table. */
@Component
public class CatalogOrphanReconciler {
    private final CatalogImageStore store;private final CatalogStorageProperties limits;private final JdbcTemplate db;
    private CatalogImageStore.Scan cursor;private int kindIndex;
    public CatalogOrphanReconciler(CatalogImageStore store,CatalogStorageProperties limits,JdbcTemplate db){this.store=store;this.limits=limits;this.db=db;}
    @Scheduled(initialDelayString="${catalog.storage.reconciliation-initial-delay-ms:300000}",fixedDelayString="${catalog.storage.reconciliation-delay-ms:60000}")
    public void scheduled(){if(limits.isReconciliationEnabled())reconcile();}
    public synchronized int reconcile() {
        int removed=0,inspected=0,completed=0;Instant cutoff=Instant.now().minus(limits.getOrphanMinAge());
        try(var lease=store.lease()) {
            while(inspected<limits.getReconciliationBatchSize()&&completed<CatalogImageStore.Kind.values().length){
                if(cursor==null)cursor=store.scan(CatalogImageStore.Kind.values()[kindIndex]);
                if(!cursor.iterator.hasNext()){cursor.close();cursor=null;kindIndex=(kindIndex+1)%CatalogImageStore.Kind.values().length;completed++;continue;}
                Path name=cursor.iterator.next().getFileName();inspected++;
                if(!name.toString().matches("[0-9a-f]{32}\\.png"))continue;
                BasicFileAttributes attrs;
                try{attrs=cursor.directory.getFileAttributeView(name,BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();}
                catch(NoSuchFileException e){continue;}
                if(!attrs.isRegularFile()||attrs.isSymbolicLink()||!attrs.lastModifiedTime().toInstant().isBefore(cutoff))continue;
                String key=cursor.kind.folder+"/"+name;
                boolean referenced=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM categories WHERE image_object_key=? UNION ALL SELECT 1 FROM tasks WHERE image_object_key=?)",Boolean.class,key,key));
                if(!referenced&&Boolean.TRUE.equals(db.queryForObject("SELECT to_regclass('promotional_banners') IS NOT NULL",Boolean.class)))referenced=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM promotional_banners WHERE image_object_key=?)",Boolean.class,key));
                if(!referenced){try{store.delete(lease,key);removed++;}catch(NoSuchFileException ignored){}}
            }
            return removed;
        }catch(IOException e){close();throw CatalogImageStore.unavailable();}
    }
    @PreDestroy public synchronized void close(){if(cursor!=null){try{cursor.close();}catch(IOException ignored){}cursor=null;}}
}
