package com.dosth.backend.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Revalidated at delivery time: an event payload alone never grants access to a booking. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperNotificationAudience {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    private final JdbcTemplate jdbc;
    public HelperNotificationAudience(JdbcTemplate jdbc){this.jdbc=jdbc;}
    /** Match actor-before-booking order; never acquire identity locks after a booking lock. */
    public void lockDelivery(long user,long booking){
        if(user>0){
            jdbc.queryForList("SELECT h.user_id FROM helper_profiles h JOIN users u ON u.id=h.user_id WHERE u.id=? FOR SHARE OF h,u",user);
            jdbc.queryForList("SELECT id FROM users WHERE id=? FOR SHARE",user);
        }
        jdbc.queryForList("SELECT id FROM bookings WHERE id=? FOR UPDATE",booking);
    }
    public boolean allowed(long user,long booking,String type){
        if(type.equals("assignment.cancelled")&&lifecycle!=null&&lifecycle.enabled())return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM booking_assignment_history a JOIN users u ON u.id=a.helper_id
                JOIN helper_profiles h ON h.user_id=u.id WHERE a.booking_id=? AND a.helper_id=? AND a.status='CANCELLED'
                AND u.role='HELPER' AND u.status='ACTIVE' AND h.approval_status='APPROVED')
            """,Boolean.class,booking,user));
        if(type.startsWith("dispatch."))return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM helper_job_offers o JOIN users u ON u.id=o.helper_id
                JOIN helper_profiles h ON h.user_id=u.id WHERE o.booking_id=? AND o.helper_id=?
                AND u.role='HELPER' AND u.status='ACTIVE' AND h.approval_status='APPROVED'
                AND (?<>'dispatch.request' OR (o.status='PENDING' AND o.expires_at>now())))
            """,Boolean.class,booking,user,type));
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM bookings b JOIN users u ON u.id=? WHERE b.id=? AND u.status='ACTIVE'
                AND ((b.customer_id=u.id AND u.role='CUSTOMER') OR (b.helper_id=u.id AND u.role='HELPER'
                AND EXISTS(SELECT 1 FROM helper_profiles h WHERE h.user_id=u.id AND h.approval_status='APPROVED'))))
            """,Boolean.class,user,booking));
    }
    /** Delivery relevance is separate from recipient authorization and never revokes a valid identity. */
    public boolean obsolete(long booking,String type){
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM bookings b WHERE b.id=? AND NOT CASE ?
                    WHEN 'booking.assigned' THEN b.status IN ('ASSIGNED','EN_ROUTE')
                    WHEN 'booking.reassigning' THEN b.status='SEARCHING'
                    WHEN 'booking.no_helper' THEN b.status='NO_HELPER'
                    WHEN 'booking.cancelled' THEN b.status='CANCELLED'
                    WHEN 'job.en_route' THEN b.status='EN_ROUTE'
                    WHEN 'job.arrived' THEN b.status='EN_ROUTE'
                    WHEN 'customer.ready' THEN b.status='EN_ROUTE'
                    WHEN 'job.started' THEN b.status='STARTED'
                    WHEN 'job.completed' THEN b.status IN ('COMPLETED','PAID')
                    ELSE true END)
            """,Boolean.class,booking,type));
    }
    public boolean validGeneration(long user,long booking,String type,int generation){
        boolean generationManaged=lifecycle!=null&&lifecycle.enabled()||scheduledPolicy!=null&&scheduledPolicy.enabled();
        if(!generationManaged)return true;
        if(type.equals("assignment.cancelled")&&lifecycle!=null&&lifecycle.enabled())return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_assignment_history WHERE booking_id=? AND helper_id=? AND assignment_generation=? AND status='CANCELLED')",Boolean.class,booking,user,generation));
        if(type.equals("dispatch.withdrawn"))return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE booking_id=? AND helper_id=? AND assignment_generation=? AND status='WITHDRAWN')",Boolean.class,booking,user,generation));
        int current=lifecycle!=null&&lifecycle.enabled()?lifecycle.generation(booking):jdbc.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?",Integer.class,booking);
        return current==generation;
    }
}
