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
    private final JdbcTemplate jdbc;
    public HelperNotificationAudience(JdbcTemplate jdbc){this.jdbc=jdbc;}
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
    public boolean validGeneration(long user,long booking,String type,int generation){
        if(lifecycle==null||!lifecycle.enabled())return true;
        if(type.equals("assignment.cancelled"))return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_assignment_history WHERE booking_id=? AND helper_id=? AND assignment_generation=? AND status='CANCELLED')",Boolean.class,booking,user,generation));
        if(type.equals("dispatch.withdrawn"))return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE booking_id=? AND helper_id=? AND assignment_generation=? AND status='WITHDRAWN')",Boolean.class,booking,user,generation));
        return lifecycle.generation(booking)==generation;
    }
}
