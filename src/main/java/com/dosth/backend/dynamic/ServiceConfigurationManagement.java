package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.*;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.AdminAuditLogService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;
@Service
public class ServiceConfigurationManagement {
 public record Draft(String pricingModel,JsonNode definition,boolean supportsInstant,boolean supportsScheduled,Instant effectiveFrom,Instant effectiveUntil,long expectedVersion){}
 private final JdbcTemplate db;private final ObjectMapper json;private final ServiceConfigurationValidator validator;private final AdminAuditLogService audit;
 public ServiceConfigurationManagement(JdbcTemplate db,ObjectMapper json,ServiceConfigurationValidator validator,AdminAuditLogService audit){this.db=db;this.json=json;this.validator=validator;this.audit=audit;}
 private ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"SERVICE_CONFIGURATION_NOT_FOUND","Service configuration not found");}
 private void parent(long category,long task){if(db.queryForList("SELECT id FROM categories WHERE id=? FOR UPDATE",Long.class,category).isEmpty()||db.queryForList("SELECT id FROM tasks WHERE id=? AND category_id=? FOR UPDATE",Long.class,task,category).isEmpty())throw missing();}
 private Map<String,Object> configuration(long category,long task){parent(category,task);return db.queryForList("SELECT * FROM service_configurations WHERE task_id=? FOR UPDATE",task).stream().findFirst().orElseThrow(this::missing);}
 private void expected(Map<String,Object> c,long version){if(((Number)c.get("lock_version")).longValue()!=version)throw new ApiException(HttpStatus.CONFLICT,"CONFIGURATION_VERSION_CONFLICT","Configuration changed; reload and retry");}
 private void validate(Draft d){ServiceConfigurationValidator.require(d!=null&&d.expectedVersion()>=0,"Expected version required");validator.validate(d.pricingModel(),d.definition());ServiceConfigurationValidator.require(d.supportsInstant()||d.supportsScheduled(),"At least one booking mode is required");ServiceConfigurationValidator.require(d.effectiveFrom()==null||d.effectiveUntil()==null||d.effectiveUntil().isAfter(d.effectiveFrom()),"Invalid availability window");}
 @Transactional public List<Map<String,Object>> list(){return db.queryForList("SELECT c.*,t.category_id FROM service_configurations c JOIN tasks t ON t.id=c.task_id ORDER BY c.id LIMIT 200");}
 @Transactional public Map<String,Object> read(long category,long task){var c=configuration(category,task);var revisions=db.queryForList("SELECT * FROM service_configuration_revisions WHERE configuration_id=? ORDER BY revision DESC",c.get("id"));for(var row:revisions){try{row.put("definition",json.readTree(row.get("definition").toString()));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored definition",e);}}return Map.of("configuration",c,"revisions",revisions);}
 @Transactional public Map<String,Object> draft(long admin,long category,long task,Draft d){
  validate(d);parent(category,task);db.update("INSERT INTO service_configurations(task_id) VALUES (?) ON CONFLICT(task_id) DO NOTHING",task);var c=configuration(category,task);expected(c,d.expectedVersion());
  int revision=db.queryForObject("SELECT COALESCE(max(revision),0)+1 FROM service_configuration_revisions WHERE configuration_id=?",Integer.class,c.get("id"));
  long id=db.queryForObject("INSERT INTO service_configuration_revisions(configuration_id,revision,schema_version,pricing_model,definition,supports_instant,supports_scheduled,effective_from,effective_until,created_by) VALUES (?,?,1,?,?::jsonb,?,?,?::timestamptz,?::timestamptz,?) RETURNING id",Long.class,c.get("id"),revision,d.pricingModel(),d.definition().toString(),d.supportsInstant(),d.supportsScheduled(),d.effectiveFrom()==null?null:d.effectiveFrom().toString(),d.effectiveUntil()==null?null:d.effectiveUntil().toString(),admin);
  db.update("UPDATE service_configurations SET lock_version=lock_version+1,updated_at=now() WHERE id=?",c.get("id"));audit.logAction(admin,"SERVICE_CONFIGURATION_DRAFT_CREATED","service_configurations",((Number)c.get("id")).longValue(),Map.of("revisionId",id));return read(category,task);
 }
 @Transactional public Map<String,Object> update(long admin,long category,long task,long revision,Draft d){
  validate(d);var c=configuration(category,task);expected(c,d.expectedVersion());
  int changed=db.update("UPDATE service_configuration_revisions SET pricing_model=?,definition=?::jsonb,supports_instant=?,supports_scheduled=?,effective_from=?::timestamptz,effective_until=?::timestamptz,lock_version=lock_version+1 WHERE id=? AND configuration_id=? AND state='DRAFT'",d.pricingModel(),d.definition().toString(),d.supportsInstant(),d.supportsScheduled(),d.effectiveFrom()==null?null:d.effectiveFrom().toString(),d.effectiveUntil()==null?null:d.effectiveUntil().toString(),revision,c.get("id"));
  if(changed!=1)throw new ApiException(HttpStatus.CONFLICT,"DRAFT_REQUIRED","Only an existing draft may be updated");db.update("UPDATE service_configurations SET lock_version=lock_version+1,updated_at=now() WHERE id=?",c.get("id"));audit.logAction(admin,"SERVICE_CONFIGURATION_DRAFT_UPDATED","service_configurations",((Number)c.get("id")).longValue(),Map.of("revisionId",revision));return read(category,task);
 }
 @Transactional public Map<String,Object> publish(long admin,long category,long task,long revision,long version){
  var c=configuration(category,task);expected(c,version);var rows=db.queryForList("SELECT * FROM service_configuration_revisions WHERE id=? AND configuration_id=? AND state='DRAFT'",revision,c.get("id"));if(rows.isEmpty())throw new ApiException(HttpStatus.CONFLICT,"DRAFT_REQUIRED","Draft not found");var row=rows.getFirst();
  try{validator.validate((String)row.get("pricing_model"),json.readTree(row.get("definition").toString()));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored configuration",e);}
  if(Boolean.FALSE.equals(db.queryForObject("SELECT c.active AND t.active FROM tasks t JOIN categories c ON c.id=t.category_id WHERE t.id=?",Boolean.class,task)))throw new ApiException(HttpStatus.CONFLICT,"INACTIVE_SERVICE","Activate category and task before publication");
  db.update("UPDATE service_configuration_revisions SET state='PUBLISHED',published_at=now() WHERE id=?",revision);db.update("UPDATE service_configurations SET published_revision_id=?,active=true,lock_version=lock_version+1,updated_at=now() WHERE id=?",revision,c.get("id"));audit.logAction(admin,"SERVICE_CONFIGURATION_PUBLISHED","service_configurations",((Number)c.get("id")).longValue(),Map.of("revisionId",revision));return read(category,task);
 }
 @Transactional public Map<String,Object> deactivate(long admin,long category,long task,long version){var c=configuration(category,task);expected(c,version);db.update("UPDATE service_configurations SET active=false,lock_version=lock_version+1,updated_at=now() WHERE id=?",c.get("id"));audit.logAction(admin,"SERVICE_CONFIGURATION_DEACTIVATED","service_configurations",((Number)c.get("id")).longValue(),Map.of());return read(category,task);}
}
