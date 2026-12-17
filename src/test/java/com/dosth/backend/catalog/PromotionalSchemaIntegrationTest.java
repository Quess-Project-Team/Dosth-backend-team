package com.dosth.backend.catalog;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import static org.assertj.core.api.Assertions.*;

class PromotionalSchemaIntegrationTest extends CatalogApiTestSupport {
 private UUID offer(){UUID id=UUID.randomUUID();db.update("INSERT INTO booking_offers(id) VALUES (?)",id);return id;}
 private long version(UUID offer,String type,Object percentage,Object amount){return db.queryForObject("INSERT INTO booking_offer_versions(offer_id,version,title,currency,discount_type,percentage,amount_minor,created_by) VALUES (?,1,'Synthetic offer','INR',?,?,?,?) RETURNING id",Long.class,offer,type,percentage,amount,admin);}
 @Test void inactiveDefaultsImmutableHistoryAndOwnedVersionPointer(){
  UUID first=offer(),second=offer();assertThat(db.queryForObject("SELECT active FROM booking_offers WHERE id=?",Boolean.class,first)).isFalse();long revision=version(first,"PERCENTAGE",10,null);
  assertThatThrownBy(()->db.update("UPDATE booking_offers SET active=true WHERE id=?",second)).isInstanceOf(DataIntegrityViolationException.class);
  assertThatThrownBy(()->db.update("UPDATE booking_offers SET current_version_id=? WHERE id=?",revision,second)).isInstanceOf(DataIntegrityViolationException.class);
  db.update("UPDATE booking_offers SET current_version_id=?,active=true WHERE id=?",revision,first);
  assertThatThrownBy(()->db.update("UPDATE booking_offer_versions SET percentage=20 WHERE id=?",revision)).isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("OFFER_VERSION_IMMUTABLE");
  assertThatThrownBy(()->db.update("DELETE FROM booking_offer_versions WHERE id=?",revision)).isInstanceOf(DataIntegrityViolationException.class);
 }
 @Test void invalidDiscountsAndWindowsAreRejected(){
  for(Object[] values:new Object[][]{{"PERCENTAGE",null,null},{"PERCENTAGE",101,null},{"PERCENTAGE",0,null},{"FIXED_AMOUNT",null,null},{"FIXED_AMOUNT",null,0},{"FIXED_AMOUNT",5,100}}){UUID id=offer();assertThatThrownBy(()->version(id,(String)values[0],values[1],values[2])).isInstanceOf(DataIntegrityViolationException.class);}
  UUID id=offer();long revision=version(id,"FIXED_AMOUNT",null,1000);assertThat(revision).isPositive();
  assertThatThrownBy(()->db.update("INSERT INTO booking_offer_versions(offer_id,version,title,currency,discount_type,percentage,created_by,starts_at,ends_at) VALUES (?,2,'Bad window','INR','PERCENTAGE',10,?,now(),now()-interval '1 second')",id,admin)).isInstanceOf(DataIntegrityViolationException.class);
 }
 @Test void bannerNavigationAndMediaCannotBePartiallyPersisted(){
  UUID id=UUID.randomUUID();db.update("INSERT INTO promotional_banners(id,title,placement,created_by) VALUES (?,'Synthetic banner','CUSTOMER_HOME',?)",id,admin);assertThat(db.queryForObject("SELECT active FROM promotional_banners WHERE id=?",Boolean.class,id)).isFalse();
  assertThatThrownBy(()->db.update("UPDATE promotional_banners SET image_object_key='banners/x' WHERE id=?",id)).isInstanceOf(DataIntegrityViolationException.class);
  assertThatThrownBy(()->db.update("UPDATE promotional_banners SET action_type='SERVICE' WHERE id=?",id)).isInstanceOf(DataIntegrityViolationException.class);
  long first=category(true),second=category(true),task=task(second,true);
  assertThatThrownBy(()->db.update("UPDATE promotional_banners SET action_type='SERVICE',category_id=?,task_id=? WHERE id=?",first,task,id)).isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("BANNER_SERVICE_CATEGORY_MISMATCH");
  db.update("UPDATE promotional_banners SET action_type='SERVICE',category_id=?,task_id=? WHERE id=?",second,task,id);
 }
}
