package com.dosth.backend.catalog;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class ServiceConfigurationSchemaIntegrationTest extends CatalogApiTestSupport {
 private long configuration(){return db.queryForObject("INSERT INTO service_configurations(task_id) VALUES (?) RETURNING id",Long.class,task(category(true),true));}
 private long revision(long id){return db.queryForObject("INSERT INTO service_configuration_revisions(configuration_id,revision,schema_version,pricing_model,definition,created_by) VALUES (?,1,1,'FIXED','{}',?) RETURNING id",Long.class,id,admin);}
 @Test void draftPublicationAndHistoricalImmutability(){
  long id=configuration(),version=revision(id);
  assertThat(db.queryForObject("SELECT active FROM service_configurations WHERE id=?",Boolean.class,id)).isFalse();
  assertThatThrownBy(()->db.update("UPDATE service_configurations SET active=true WHERE id=?",id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  assertThatThrownBy(()->db.update("UPDATE service_configurations SET published_revision_id=? WHERE id=?",version,id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  db.update("UPDATE service_configuration_revisions SET state='PUBLISHED',published_at=now() WHERE id=?",version);
  db.update("UPDATE service_configurations SET published_revision_id=?,active=true WHERE id=?",version,id);
  assertThatThrownBy(()->db.update("UPDATE service_configuration_revisions SET definition='{\"priceMinor\":1}' WHERE id=?",version)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  assertThatThrownBy(()->db.update("DELETE FROM service_configuration_revisions WHERE id=?",version)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  db.update("UPDATE service_configurations SET active=false WHERE id=?",id);
  assertThat(db.queryForObject("SELECT state FROM service_configuration_revisions WHERE id=?",String.class,version)).isEqualTo("PUBLISHED");
 }
 @Test void rejectsCrossConfigurationPointersAndInvalidDefinitions(){
  long a=configuration(),b=configuration(),version=revision(a);
  db.update("UPDATE service_configuration_revisions SET state='PUBLISHED',published_at=now() WHERE id=?",version);
  assertThatThrownBy(()->db.update("UPDATE service_configurations SET published_revision_id=? WHERE id=?",version,b)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  assertThatThrownBy(()->db.update("INSERT INTO service_configuration_revisions(configuration_id,revision,schema_version,pricing_model,definition,created_by) VALUES (?,2,1,'BAD','{}',?)",a,admin)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  assertThatThrownBy(()->db.update("INSERT INTO service_configuration_revisions(configuration_id,revision,schema_version,pricing_model,definition,created_by) VALUES (?,2,1,'FIXED','[]',?)",a,admin)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
 }
}
