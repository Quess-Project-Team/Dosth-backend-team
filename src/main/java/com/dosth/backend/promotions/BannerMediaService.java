package com.dosth.backend.promotions;
import com.dosth.backend.catalog.media.*;
import com.dosth.backend.service.AdminAuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@Service
public class BannerMediaService {
 public record Image(String imageUrl,String mediaType,long sizeBytes,String sha256){}
 public record Delivery(byte[] bytes,String mediaType,String sha256){}
 private final JdbcTemplate db;private final BannerService banners;private final CatalogImageStore store;private final AdminAuditLogService audit;
 public BannerMediaService(JdbcTemplate db,BannerService banners,CatalogImageStore store,AdminAuditLogService audit){this.db=db;this.banners=banners;this.store=store;this.audit=audit;}
 private CatalogImageStore.Lease transactionLease(){
  if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Transactional media update required");
  var lease=store.lease();try{TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCompletion(int status){lease.close();}});return lease;}catch(RuntimeException e){lease.close();throw e;}
 }
 @Transactional public Image replace(long admin,UUID id,MultipartFile file){
  banners.row(id,false);var normalized=store.normalize(file);var lease=transactionLease();var stored=store.write(lease,CatalogImageStore.Kind.BANNER,normalized);banners.row(id,true);
  db.update("UPDATE promotional_banners SET image_object_key=?,image_media_type=?,image_size_bytes=?,image_sha256=?,lock_version=lock_version+1,updated_at=now() WHERE id=?",stored.key(),stored.mediaType(),stored.sizeBytes(),stored.sha256(),id);
  audit.logAction(admin,"PROMOTIONAL_BANNER_IMAGE_REPLACED","promotional_banners",null,Map.of("bannerId",id.toString(),"sha256",stored.sha256()));return new Image(BannerService.imageUrl(id,stored.sha256()),stored.mediaType(),stored.sizeBytes(),stored.sha256());
 }
 @Transactional public void remove(long admin,UUID id){
  transactionLease();var row=banners.row(id,true);if(row.get("image_object_key")==null)return;
  db.update("UPDATE promotional_banners SET image_object_key=NULL,image_media_type=NULL,image_size_bytes=NULL,image_sha256=NULL,lock_version=lock_version+1,updated_at=now() WHERE id=?",id);audit.logAction(admin,"PROMOTIONAL_BANNER_IMAGE_REMOVED","promotional_banners",null,Map.of("bannerId",id.toString()));
 }
 @Transactional(readOnly=true) public Delivery image(UUID id,String version,boolean preview){
  try(var lease=store.lease()){
   var row=banners.row(id,false);if(!preview&&!banners.visible(row)||row.get("image_object_key")==null)throw CatalogImageStore.notFound();String sha=((String)row.get("image_sha256")).trim();if(version!=null&&!version.equalsIgnoreCase(sha))throw CatalogImageStore.notFound();
   return new Delivery(store.read(lease,(String)row.get("image_object_key"),((Number)row.get("image_size_bytes")).longValue(),sha),(String)row.get("image_media_type"),sha);
  }
 }
}
