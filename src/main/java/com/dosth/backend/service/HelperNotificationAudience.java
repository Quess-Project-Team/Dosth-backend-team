package com.dosth.backend.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Revalidated at delivery time: an event payload alone never grants access to a booking. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperNotificationAudience {
    private final JdbcTemplate jdbc;
    public HelperNotificationAudience(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public boolean allowed(long user,long booking,String type){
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
}
