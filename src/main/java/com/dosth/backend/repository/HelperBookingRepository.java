package com.dosth.backend.repository;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.service.HelperWorkflowActor.Actor;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class HelperBookingRepository {
    private static final String SELECT="""
        SELECT NULL::jsonb AS dynamic_pricing,b.*,c.name AS category_name,ST_Y(b.service_location::geometry) AS latitude,
        ST_X(b.service_location::geometry) AS longitude,s.started_at,s.ended_at
        FROM bookings b JOIN categories c ON c.id=b.category_id LEFT JOIN job_sessions s ON s.booking_id=b.id
        """;
    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.dosth.backend.dynamic.DynamicBookingDetails dynamic;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.HelperWorkflowProperties policy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    public HelperBookingRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public Booking find(long id,boolean lock){
        if(id<=0)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_BOOKING","A positive booking ID is required");
        return jdbc.query(select()+" WHERE b.id=?"+(lock?" FOR UPDATE OF b":""),this::map,id).stream().findFirst()
            .orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking is unavailable"));
    }
    public Booking owned(Actor actor,long id,boolean lock){
        Booking b=find(id,lock);
        if(actor.role().equals("HELPER")?!Objects.equals(b.helperId(),actor.id()):b.customerId()!=actor.id())throw HelperAccess.missing();
        return b;
    }
    public Page<Booking> list(Actor actor,int page,int size,String state){
        return list(actor,page,size,state,null,new com.dosth.backend.service.HelperReportingRange(null,null,ZoneOffset.UTC,"ALL"));
    }
    public Page<Booking> list(Actor actor,int page,int size,String state,String status,com.dosth.backend.service.HelperReportingRange range){
        if(page<0||size<1||size>100||state!=null&&!Set.of("ACTIVE","HISTORY").contains(state))throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","Use page >= 0, size 1-100 and ACTIVE or HISTORY");
        String owner=actor.role().equals("HELPER")?"b.helper_id":"b.customer_id";
        String filter=state==null?"":state.equals("ACTIVE")?" AND b.status IN ('SEARCHING','ASSIGNED','EN_ROUTE','STARTED')":" AND b.status IN ('COMPLETED','PAID','CANCELLED','NO_HELPER','DISPUTED')";
        if(status!=null&&!Set.of("SEARCHING","ASSIGNED","EN_ROUTE","STARTED","COMPLETED","PAID","CANCELLED","NO_HELPER","DISPUTED").contains(status))throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","Unsupported booking status");
        String where=" WHERE "+owner+"=:owner"+filter+" AND (CAST(:status AS text) IS NULL OR b.status::text=:status) AND (CAST(:start AS timestamptz) IS NULL OR b.created_at>=:start) AND (CAST(:end AS timestamptz) IS NULL OR b.created_at<:end)";
        var args=new org.springframework.jdbc.core.namedparam.MapSqlParameterSource().addValue("owner",actor.id()).addValue("status",status).addValue("start",range.start()).addValue("end",range.endExclusive()).addValue("size",size).addValue("offset",(long)page*size);
        var named=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        long count=named.queryForObject("SELECT count(*) FROM bookings b"+where,args,Long.class);
        var rows=named.query(select()+where+" ORDER BY b.created_at DESC,b.id DESC LIMIT :size OFFSET :offset",args,this::map);
        return new Page<>(rows,page,size,count,"BOOKING_CREATED_AT",range.zone().getId(),range.from(),range.to());
    }
    public Page<Booking> upcomingScheduled(Actor actor,int page,int size,Instant now){
        if(!actor.role().equals("HELPER"))throw HelperAccess.missing();
        if(page<0||size<1||size>100)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","Use page >= 0 and size 1-100");
        String where=" WHERE b.helper_id=:helper AND b.booking_type='SCHEDULED' AND b.scheduled_at>=:now"
                +" AND b.status IN ('ASSIGNED','EN_ROUTE') AND EXISTS (SELECT 1 FROM scheduled_fulfilment_assignments a"
                +" WHERE a.booking_id=b.id AND a.assignment_generation=b.assignment_generation)";
        var args=new org.springframework.jdbc.core.namedparam.MapSqlParameterSource().addValue("helper",actor.id())
                .addValue("now",at(now)).addValue("size",size).addValue("offset",(long)page*size);
        var named=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        long count=named.queryForObject("SELECT count(*) FROM bookings b"+where,args,Long.class);
        var rows=named.query(select()+where+" ORDER BY b.scheduled_at,b.id LIMIT :size OFFSET :offset",args,this::map);
        return new Page<>(rows,page,size,count,"SCHEDULED_AT",ZoneOffset.UTC.getId(),null,null);
    }
    public void transition(long id,String from,String to,Instant now){
        int changed=jdbc.update("UPDATE bookings SET status=?::booking_status,updated_at=? WHERE id=? AND status=?::booking_status",to,at(now),id,from);
        if(changed!=1)throw conflict();
    }
    public void event(long booking,long actor,String type,Instant now){
        if(generationsEnabled())jdbc.update("INSERT INTO booking_events(booking_id,actor_user_id,event_type,occurred_at,assignment_generation) SELECT id,?,?,?,assignment_generation FROM bookings WHERE id=?",actor,type,at(now),booking);
        else jdbc.update("INSERT INTO booking_events(booking_id,actor_user_id,event_type,occurred_at) VALUES (?,?,?,?)",booking,actor,type,at(now));
        jdbc.update("INSERT INTO audit_logs(actor_user_id,action,entity_type,entity_id) VALUES (?,?,'BOOKING',?)",actor,"HELPER_"+type,booking);
    }
    public void event(long booking,long actor,String type,String payloadJson,Instant now){
        if(generationsEnabled())jdbc.update("INSERT INTO booking_events(booking_id,actor_user_id,event_type,payload,occurred_at,assignment_generation) SELECT id,?,?,?::jsonb,?,assignment_generation FROM bookings WHERE id=?",actor,type,payloadJson,at(now),booking);
        else jdbc.update("INSERT INTO booking_events(booking_id,actor_user_id,event_type,payload,occurred_at) VALUES (?,?,?,?::jsonb,?)",booking,actor,type,payloadJson,at(now));
        jdbc.update("INSERT INTO audit_logs(actor_user_id,action,entity_type,entity_id) VALUES (?,?,'BOOKING',?)",actor,"HELPER_"+type,booking);
    }
    public static OffsetDateTime at(Instant instant){return instant.atOffset(ZoneOffset.UTC);}
    public static ApiException conflict(){return new ApiException(HttpStatus.CONFLICT,"BOOKING_CONFLICT","Booking is no longer in the required state");}
    private String select(){return dynamic==null?SELECT:SELECT.replace("NULL::jsonb AS dynamic_pricing",dynamic.projection()+" AS dynamic_pricing");}
    private Booking map(ResultSet r,int n)throws SQLException{
        return new Booking(r.getLong("id"),r.getLong("customer_id"),r.getObject("helper_id",Long.class),r.getLong("category_id"),r.getString("category_name"),r.getString("booking_type"),r.getString("status"),r.getString("address_text"),r.getDouble("latitude"),r.getDouble("longitude"),time(r,"scheduled_at"),r.getBigDecimal("estimated_hours"),r.getBigDecimal("hourly_rate_snapshot"),time(r,"started_at"),time(r,"ended_at"),generationsEnabled()?r.getInt("assignment_generation"):0,dynamic==null?null:dynamic.parse(r.getString("dynamic_pricing")));
    }
    private boolean generationsEnabled(){return policy!=null&&policy.lifecycle().enabled()||scheduledPolicy!=null&&scheduledPolicy.enabled();}
    private Instant time(ResultSet r,String field)throws SQLException{var t=r.getObject(field,OffsetDateTime.class);return t==null?null:t.toInstant();}
    private static class HelperAccess{static ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking is unavailable");}}
}
