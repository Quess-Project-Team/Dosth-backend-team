package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.Page;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.OffsetDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Completed-job feedback only; Customer identity, contact and moderation metadata are private. */
@Service
public class HelperReviewReadService {
    private static final String FROM="""
        FROM ratings r JOIN bookings b ON b.id=r.booking_id
        JOIN job_sessions s ON s.booking_id=b.id
        WHERE r.to_user_id=? AND b.helper_id=r.to_user_id AND b.customer_id=r.from_user_id
        AND NOT r.is_hidden AND s.ended_at IS NOT NULL AND b.status IN ('COMPLETED','PAID','DISPUTED')
        """;
    private final JdbcTemplate jdbc;
    private final HelperMobileActor actors;
    public HelperReviewReadService(JdbcTemplate jdbc,HelperMobileActor actors){this.jdbc=jdbc;this.actors=actors;}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Review(long id,long bookingId,int score,String comment,OffsetDateTime createdAt){}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<Review> read(Authentication auth,int page,int size){
        long helper=actors.requireOperationalHelper(auth,false);
        if(page<0||size<1||size>100)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","Use page >= 0 and size 1-100");
        long total=jdbc.queryForObject("SELECT count(*) "+FROM,Long.class,helper);
        var rows=jdbc.query("SELECT r.id,r.booking_id,r.score,r.comment,r.created_at "+FROM+" ORDER BY r.created_at DESC,r.id DESC LIMIT ? OFFSET ?",
            (r,n)->new Review(r.getLong(1),r.getLong(2),r.getInt(3),r.getString(4),r.getObject(5,OffsetDateTime.class)),helper,size,(long)page*size);
        return new Page<>(rows,page,size,total);
    }
}
