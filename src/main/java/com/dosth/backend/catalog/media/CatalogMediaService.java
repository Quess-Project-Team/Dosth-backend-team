package com.dosth.backend.catalog.media;

import com.dosth.backend.catalog.CatalogMediaUrls;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.AdminAuditLogService;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import org.springframework.web.multipart.MultipartFile;
import static com.dosth.backend.catalog.media.CatalogImageStore.Kind;

@Service
public class CatalogMediaService {
    public record Image(String imageUrl,String mediaType,long sizeBytes,String sha256) {}
    public record Upload(Image image,boolean created) {}
    public record Delivery(byte[] bytes,String mediaType,String sha256) {}
    private final JdbcTemplate db;private final CatalogImageStore store;private final AdminAuditLogService audit;
    public CatalogMediaService(JdbcTemplate db,CatalogImageStore store,AdminAuditLogService audit){this.db=db;this.store=store;this.audit=audit;}
    private ApiException missing(Kind kind){return new ApiException(HttpStatus.NOT_FOUND,kind==Kind.CATEGORY?"CATEGORY_NOT_FOUND":"TASK_NOT_FOUND","Catalog resource not found");}
    private Map<String,Object> entity(Kind kind,long parent,long id,boolean lock) {
        if(kind==Kind.TASK){
            var parents=db.queryForList("SELECT id FROM categories WHERE id=?"+(lock?" FOR UPDATE":""),Long.class,parent);
            if(parents.isEmpty())throw missing(Kind.CATEGORY);
        }
        String query="SELECT image_object_key,image_sha256 FROM "+kind.folder+" WHERE id=?"+(kind==Kind.TASK?" AND category_id=?":"")+(lock?" FOR UPDATE":"");
        var rows=kind==Kind.TASK?db.queryForList(query,id,parent):db.queryForList(query,id);
        if(rows.isEmpty())throw missing(kind);return rows.getFirst();
    }
    private CatalogImageStore.Lease transactionLease() {
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Catalog media reference changes require a transaction");
        var lease=store.lease();
        try {TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCompletion(int status){lease.close();}});return lease;}
        catch(RuntimeException e){lease.close();throw e;}
    }
    private Upload replace(Kind kind,long admin,long parent,long id,MultipartFile file) {
        entity(kind,parent,id,false);
        var image=store.normalize(file);
        var lease=transactionLease();
        var stored=store.write(lease,kind,image);
        var previous=entity(kind,parent,id,true);
        db.update("UPDATE "+kind.folder+" SET image_object_key=?,image_media_type=?,image_size_bytes=?,image_sha256=? WHERE id=?",
                stored.key(),stored.mediaType(),stored.sizeBytes(),stored.sha256(),id);
        String url=kind==Kind.CATEGORY?CatalogMediaUrls.category(id,stored.sha256()):CatalogMediaUrls.task(id,stored.sha256());
        audit.logAction(admin,"CATALOG_IMAGE_REPLACED",kind.folder,id,Map.of("imageSha256",stored.sha256(),"sizeBytes",stored.sizeBytes()));
        return new Upload(new Image(url,stored.mediaType(),stored.sizeBytes(),stored.sha256()),previous.get("image_object_key")==null);
    }
    @Transactional public Upload replaceCategory(long admin,long id,MultipartFile file){return replace(Kind.CATEGORY,admin,id,id,file);}
    @Transactional public Upload replaceTask(long admin,long category,long task,MultipartFile file){return replace(Kind.TASK,admin,category,task,file);}
    private void remove(Kind kind,long admin,long parent,long id) {
        transactionLease();var previous=entity(kind,parent,id,true);if(previous.get("image_object_key")==null)return;
        db.update("UPDATE "+kind.folder+" SET image_object_key=NULL,image_media_type=NULL,image_size_bytes=NULL,image_sha256=NULL WHERE id=?",id);
        audit.logAction(admin,"CATALOG_IMAGE_REMOVED",kind.folder,id,Map.of("removed",true));
    }
    @Transactional public void removeCategory(long admin,long id){remove(Kind.CATEGORY,admin,id,id);}
    @Transactional public void removeTask(long admin,long category,long task){remove(Kind.TASK,admin,category,task);}
    private Delivery published(Kind kind,long id,String version) {
        try(var lease=store.lease()) {
            String query=kind==Kind.CATEGORY
                    ?"SELECT image_object_key,image_media_type,image_size_bytes,image_sha256 FROM categories WHERE id=? AND active"
                    :"SELECT t.image_object_key,t.image_media_type,t.image_size_bytes,t.image_sha256 FROM tasks t JOIN categories c ON c.id=t.category_id WHERE t.id=? AND t.active AND c.active";
            var rows=db.queryForList(query,id);
            if(rows.isEmpty()||rows.getFirst().get("image_object_key")==null)throw CatalogImageStore.notFound();
            var row=rows.getFirst();String sha=((String)row.get("image_sha256")).trim();
            if(version!=null&&!version.equalsIgnoreCase(sha))throw CatalogImageStore.notFound();
            return new Delivery(store.read(lease,(String)row.get("image_object_key"),((Number)row.get("image_size_bytes")).longValue(),sha),(String)row.get("image_media_type"),sha);
        }
    }
    @Transactional(readOnly=true) public Delivery publishedCategory(long id,String version){return published(Kind.CATEGORY,id,version);}
    @Transactional(readOnly=true) public Delivery publishedTask(long id,String version){return published(Kind.TASK,id,version);}
}
