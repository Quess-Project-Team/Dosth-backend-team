package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.repository.HelperBookingRepository;
import java.time.*;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.*;

@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperFeedbackService {
    private final JdbcTemplate jdbc;private final HelperWorkflowActor actors;private final HelperBookingRepository bookings;private final Clock clock;
    public HelperFeedbackService(JdbcTemplate jdbc,HelperWorkflowActor actors,HelperBookingRepository bookings,@Qualifier("helperMobileClock") Clock clock){this.jdbc=jdbc;this.actors=actors;this.bookings=bookings;this.clock=clock;}
    @Transactional public Created rate(Authentication auth,long booking,Rating rating){
        var actor=actors.operationalParticipant(auth,true);var snapshot=bookings.owned(actor,booking,false);
        // Serialize aggregate recalculation across different bookings rated for the same Helper.
        jdbc.queryForList("SELECT user_id FROM helper_profiles WHERE user_id=? FOR UPDATE",snapshot.helperId());
        var b=finished(actor,booking);long to=actor.role().equals("HELPER")?b.customerId():b.helperId();
        if(rating.score()<1||rating.score()>5||rating.comment()!=null&&rating.comment().length()>2000)throw invalid();
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM ratings WHERE booking_id=? AND from_user_id=?)",Boolean.class,booking,actor.id())))throw conflict();
        long id=jdbc.queryForObject("INSERT INTO ratings(booking_id,from_user_id,to_user_id,score,comment) VALUES (?,?,?,?,?) RETURNING id",Long.class,booking,actor.id(),to,rating.score(),rating.comment());
        if(actor.role().equals("CUSTOMER"))jdbc.update("""
            UPDATE helper_profiles SET rating_count=x.n,rating_average=x.average,updated_at=?
            FROM (SELECT count(*)::integer n,COALESCE(round(avg(r.score),2),0) average FROM ratings r
                  JOIN bookings b ON b.id=r.booking_id WHERE r.to_user_id=? AND b.helper_id=r.to_user_id
                  AND b.customer_id=r.from_user_id AND NOT r.is_hidden) x WHERE user_id=?
            """,at(clock.instant()),to,to);
        bookings.event(booking,actor.id(),"rating.created",clock.instant());return new Created(id);
    }
    @Transactional public Created dispute(Authentication auth,long booking,String description){
        return dispute(auth,booking,description,null);
    }
    @Transactional public Created dispute(Authentication auth,long booking,String description,String rawCategory){
        var actor=actors.operationalParticipant(auth,true);
        if(description==null||description.isBlank()||description.length()>2000)throw invalid();
        String category=DisputeRules.normalizeCreateCategory(rawCategory);
        var b=bookings.owned(actor,booking,true);
        if(!DisputeRules.isBookingStatusEligible(b.status()))throw conflict();
        var existing=jdbc.query("SELECT id FROM disputes WHERE booking_id=? AND raised_by=? AND status IN ('OPEN'::dispute_status,'IN_REVIEW'::dispute_status)",(r,n)->r.getLong(1),booking,actor.id());
        if(!existing.isEmpty())throw new ApiException(HttpStatus.CONFLICT,"DISPUTE_EXISTS","A dispute has already been submitted for this booking");
        Instant now=clock.instant();
        long id=jdbc.queryForObject("""
            INSERT INTO disputes(booking_id,raised_by,status,category,reason,raised_at_booking_status,created_at,updated_at)
            VALUES (?,?,'OPEN'::dispute_status,?,?,?::booking_status,?,?) RETURNING id
            """,Long.class,booking,actor.id(),category,description.trim(),b.status(),at(now),at(now));
        bookings.event(booking,actor.id(),"dispute.created",now);return new Created(id);
    }
    private Booking finished(HelperWorkflowActor.Actor a,long id){var b=bookings.owned(a,id,true);if(b.helperId()==null||b.endedAt()==null||!Set.of("COMPLETED","PAID","DISPUTED").contains(b.status()))throw conflict();return b;}
    private ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_FEEDBACK","Check feedback fields");}
}
