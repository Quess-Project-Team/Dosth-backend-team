package com.dosth.backend.promotions;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.AdminAuditLogService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class BannerService {
 private static final Set<String> FIELDS=Set.of("title","description","accessibilityLabel","placement","active","displayOrder","startsAt","endsAt","action","expectedVersion");
 private static final Set<String> PLACEMENTS=Set.of("CUSTOMER_HOME","SERVICE_DETAILS","BOOKING");
 private final JdbcTemplate db;private final ObjectMapper json;private final AdminAuditLogService audit;
 public BannerService(JdbcTemplate db,ObjectMapper json,AdminAuditLogService audit){this.db=db;this.json=json;this.audit=audit;}
 static void require(boolean ok,String message){if(!ok)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_PROMOTION",message);}
 static ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"BANNER_NOT_FOUND","Banner not found");}
 public static String imageUrl(UUID id,String sha){return sha==null?null:"/api/v1/promotions/banners/"+id+"/image?v="+sha.trim();}
 private static String timestamp(Object value){return value==null?null:((java.sql.Timestamp)value).toInstant().truncatedTo(ChronoUnit.MILLIS).toString();}
 ObjectNode view(Map<String,Object> row){
  var result=json.createObjectNode();UUID id=(UUID)row.get("id");result.put("id",id.toString());
  result.put("title",(String)row.get("title"));result.put("description",(String)row.get("description"));result.put("accessibilityLabel",(String)row.get("accessibility_label"));result.put("placement",(String)row.get("placement"));result.put("active",(Boolean)row.get("active"));result.put("displayOrder",((Number)row.get("display_order")).intValue());result.put("startsAt",timestamp(row.get("starts_at")));result.put("endsAt",timestamp(row.get("ends_at")));result.put("imageUrl",imageUrl(id,(String)row.get("image_sha256")));result.put("version",((Number)row.get("lock_version")).longValue());
  var action=result.putObject("action");action.put("type",(String)row.get("action_type"));if(row.get("category_id")!=null)action.put("categoryId",((Number)row.get("category_id")).longValue());if(row.get("task_id")!=null)action.put("taskId",((Number)row.get("task_id")).longValue());if(row.get("offer_id")!=null)action.put("offerId",row.get("offer_id").toString());return result;
 }
 Map<String,Object> row(UUID id,boolean lock){return db.queryForList("SELECT * FROM promotional_banners WHERE id=?"+(lock?" FOR UPDATE":""),id).stream().findFirst().orElseThrow(BannerService::missing);}
 @Transactional(readOnly=true) public ObjectNode read(UUID id){return view(row(id,false));}
 @Transactional(readOnly=true) public Map<String,Object> list(String placement,Boolean active,String search,int page,int size,String sort){
  require(page>=0&&size>0&&size<=100,"Invalid pagination");if(placement!=null)require(PLACEMENTS.contains(placement),"Invalid placement");require(search==null||search.length()<=200,"Search too long");
  String order=switch(sort){case "displayOrder,asc"->"display_order ASC,id";case "displayOrder,desc"->"display_order DESC,id";case "title,asc"->"title ASC,id";case "createdAt,desc"->"created_at DESC,id";default->throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_PROMOTION_SORT","Unsupported sort");};
  String where=" WHERE (?::text IS NULL OR placement=?) AND (?::boolean IS NULL OR active=?) AND (?::text IS NULL OR title ILIKE '%'||?||'%')";
  long total=db.queryForObject("SELECT count(*) FROM promotional_banners"+where,Long.class,placement,placement,active,active,search,search);
  var items=db.queryForList("SELECT * FROM promotional_banners"+where+" ORDER BY "+order+" LIMIT ? OFFSET ?",placement,placement,active,active,search,search,size,(long)page*size).stream().map(this::view).toList();return Map.of("content",items,"page",page,"size",size,"totalElements",total,"totalPages",(total+size-1)/size);
 }
 private Instant instant(JsonNode body,String field){
  if(!body.hasNonNull(field))return null;require(body.path(field).isTextual(),"Invalid timestamp");try{Instant value=Instant.parse(body.path(field).asText());require(value.equals(value.truncatedTo(ChronoUnit.MILLIS))&&value.atOffset(ZoneOffset.UTC).getYear()>=1000&&value.atOffset(ZoneOffset.UTC).getYear()<=9999,"Use millisecond timestamps in supported year range");return value;}catch(DateTimeException e){throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_PROMOTION","Invalid timestamp");}
 }
 private void text(JsonNode body,String field,int max,boolean required){JsonNode value=body.path(field);require(!required||value.isTextual()&&!value.asText().isBlank(),field+" required");require(value.isMissingNode()||value.isNull()||value.isTextual()&&value.asText().length()<=max,"Invalid "+field);}
 private Long positive(JsonNode action,String field){JsonNode v=action.path(field);require(v.isIntegralNumber()&&v.canConvertToLong()&&v.asLong()>0&&v.asLong()<=9007199254740991L,"Invalid action identifier");return v.asLong();}
 private UUID uuid(JsonNode value){try{require(value.isTextual(),"Offer identifier required");UUID id=UUID.fromString(value.asText());require(id.toString().equals(value.asText()),"Canonical UUID required");return id;}catch(IllegalArgumentException e){throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_PROMOTION","Invalid offer identifier");}}
 @Transactional public ObjectNode save(long admin,UUID id,JsonNode supplied){
  require(supplied!=null&&supplied.isObject(),"Banner object required");supplied.fieldNames().forEachRemaining(k->require(FIELDS.contains(k),"Unknown banner field"));
  boolean create=id==null;ObjectNode body;
  if(create){id=UUID.randomUUID();body=json.createObjectNode().put("active",false).put("displayOrder",0);body.putObject("action").put("type","NONE");}
  else{var previous=row(id,true);require(supplied.path("expectedVersion").isIntegralNumber()&&supplied.path("expectedVersion").canConvertToLong(),"Expected version required");if(supplied.path("expectedVersion").asLong()!=((Number)previous.get("lock_version")).longValue())throw new ApiException(HttpStatus.CONFLICT,"BANNER_VERSION_CONFLICT","Reload banner before editing");body=view(previous);}
  supplied.fields().forEachRemaining(e->body.set(e.getKey(),e.getValue()));
  text(body,"title",200,true);text(body,"description",4000,false);text(body,"accessibilityLabel",500,false);require(body.path("placement").isTextual()&&PLACEMENTS.contains(body.path("placement").asText()),"Invalid placement");require(body.path("active").isBoolean(),"active must be boolean");require(body.path("displayOrder").isIntegralNumber()&&body.path("displayOrder").canConvertToInt()&&body.path("displayOrder").asInt()>=0,"Invalid displayOrder");
  Instant start=instant(body,"startsAt"),end=instant(body,"endsAt");require(start==null||end==null||end.isAfter(start),"Invalid activation window");
  JsonNode action=body.path("action");require(action.isObject()&&action.path("type").isTextual(),"Action required");String type=action.path("type").asText();Long category=null,task=null;UUID offer=null;
  switch(type){case "NONE"->require(action.size()==1,"Unexpected action targets");case "CATEGORY"->{require(action.size()==2,"Unexpected action targets");category=positive(action,"categoryId");}case "SERVICE"->{require(action.size()==3,"Unexpected action targets");category=positive(action,"categoryId");task=positive(action,"taskId");}case "OFFER"->{require(action.size()==2,"Unexpected action targets");offer=uuid(action.path("offerId"));}default->throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_PROMOTION","Unsupported action");}
  if(category!=null)require(!db.queryForList("SELECT id FROM categories WHERE id=?",category).isEmpty(),"Unknown category target");if(task!=null)require(!db.queryForList("SELECT id FROM tasks WHERE id=? AND category_id=?",task,category).isEmpty(),"Service/category mismatch");if(offer!=null)require(!db.queryForList("SELECT id FROM booking_offers WHERE id=?",offer).isEmpty(),"Unknown offer target");
  Object[] values={body.path("title").asText(),body.hasNonNull("description")?body.path("description").asText():null,body.hasNonNull("accessibilityLabel")?body.path("accessibilityLabel").asText():null,body.path("placement").asText(),body.path("active").asBoolean(),body.path("displayOrder").asInt(),start==null?null:start.toString(),end==null?null:end.toString(),type,category,task,offer};
  if(create){var args=new ArrayList<Object>(Arrays.asList(values));args.add(id);args.add(admin);db.update("INSERT INTO promotional_banners(title,description,accessibility_label,placement,active,display_order,starts_at,ends_at,action_type,category_id,task_id,offer_id,id,created_by) VALUES (?,?,?,?,?,?,?::timestamptz,?::timestamptz,?,?,?,?,?,?)",args.toArray());}
  else{var args=new ArrayList<Object>(Arrays.asList(values));args.add(id);db.update("UPDATE promotional_banners SET title=?,description=?,accessibility_label=?,placement=?,active=?,display_order=?,starts_at=?::timestamptz,ends_at=?::timestamptz,action_type=?,category_id=?,task_id=?,offer_id=?,lock_version=lock_version+1,updated_at=now() WHERE id=?",args.toArray());}
  audit.logAction(admin,create?"PROMOTIONAL_BANNER_CREATED":"PROMOTIONAL_BANNER_UPDATED","promotional_banners",null,Map.of("bannerId",id.toString()));return read(id);
 }
 boolean visible(Map<String,Object> row){
  if(!Boolean.TRUE.equals(row.get("active")))return false;Instant now=Instant.now();if(row.get("starts_at")!=null&&((java.sql.Timestamp)row.get("starts_at")).toInstant().isAfter(now)||row.get("ends_at")!=null&&!((java.sql.Timestamp)row.get("ends_at")).toInstant().isAfter(now))return false;
  return switch(row.get("action_type").toString()){
   case "NONE"->true;
   case "CATEGORY"->Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM categories WHERE id=? AND active)",Boolean.class,row.get("category_id")));
   case "SERVICE"->Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM tasks t JOIN categories c ON c.id=t.category_id WHERE t.id=? AND c.id=? AND t.active AND c.active)",Boolean.class,row.get("task_id"),row.get("category_id")));
   case "OFFER"->Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_offers o JOIN booking_offer_versions v ON v.id=o.current_version_id WHERE o.id=? AND o.active AND (v.starts_at IS NULL OR v.starts_at<=now()) AND (v.ends_at IS NULL OR v.ends_at>now()))",Boolean.class,row.get("offer_id")));
   default->false;
  };
 }
 @Transactional(readOnly=true) public List<ObjectNode> published(String placement){require(PLACEMENTS.contains(placement),"Invalid placement");return db.queryForList("SELECT * FROM promotional_banners WHERE placement=? AND active ORDER BY display_order,id",placement).stream().filter(this::visible).map(this::view).toList();}
}
