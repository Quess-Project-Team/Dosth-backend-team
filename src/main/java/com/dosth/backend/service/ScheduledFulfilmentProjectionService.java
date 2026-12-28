package com.dosth.backend.service;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only, participant-safe projection of durable scheduled assignment progress. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledFulfilmentProjectionService {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Progress(String status,Integer assignmentGeneration,Instant scheduledAt,
            String reconfirmationStatus,Instant reconfirmedAt,String readinessStatus,Instant readinessCheckedAt) {}

    private record State(String bookingType,String bookingStatus,int generation,int reassignments,Instant scheduledAt,
            String reconfirmationStatus,Instant reconfirmedAt,String readinessStatus,Instant readinessCheckedAt) {}
    private final JdbcTemplate jdbc;

    public ScheduledFulfilmentProjectionService(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    @Transactional(readOnly=true)
    public Progress get(long bookingId) {
        var state=jdbc.query("""
                SELECT b.booking_type,b.status::text,b.assignment_generation,b.reassignment_count,b.scheduled_at,
                       a.reconfirmation_status,a.reconfirmed_at,a.readiness_status,a.readiness_checked_at
                FROM bookings b LEFT JOIN scheduled_fulfilment_assignments a
                  ON a.booking_id=b.id AND a.assignment_generation=b.assignment_generation
                WHERE b.id=?
                """,(r,n)->new State(r.getString(1),r.getString(2),r.getInt(3),r.getInt(4),
                    instant(r.getObject(5,OffsetDateTime.class)),r.getString(6),instant(r.getObject(7,OffsetDateTime.class)),
                    r.getString(8),instant(r.getObject(9,OffsetDateTime.class))),bookingId)
                .stream().findFirst().orElseThrow();
        if(!"SCHEDULED".equals(state.bookingType()))return null;
        String status=switch(state.bookingStatus()) {
            case "SEARCHING" -> state.reassignments()>0?"REPLACEMENT_IN_PROGRESS":"ADVANCE_ASSIGNMENT_PENDING";
            case "NO_HELPER" -> "UNABLE_TO_FULFIL";
            case "ASSIGNED" -> "HELPER_COMMITTED";
            case "EN_ROUTE" -> "EN_ROUTE";
            case "STARTED" -> "SERVICE_STARTED";
            case "COMPLETED","PAID" -> "COMPLETED";
            case "CANCELLED" -> "CANCELLED";
            default -> "REQUEST_RECORDED";
        };
        if("ASSIGNED".equals(state.bookingStatus())&&"CONFIRMED".equals(state.reconfirmationStatus()))status="HELPER_RECONFIRMED";
        return new Progress(status,state.generation(),state.scheduledAt(),state.reconfirmationStatus(),state.reconfirmedAt(),
                state.readinessStatus(),state.readinessCheckedAt());
    }

    private static Instant instant(OffsetDateTime value){return value==null?null:value.toInstant();}
}
