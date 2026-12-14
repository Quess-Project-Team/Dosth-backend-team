package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Atomic job-code limits in the existing dedicated Helper Redis namespace. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperJobOtpGuard {
    private static final DefaultRedisScript<Long> LIMIT=new DefaultRedisScript<>("""
        local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[2]) end
        if n>tonumber(ARGV[1]) then return -math.max(1,redis.call('TTL',KEYS[1])) end; return n
        """,Long.class);
    private final StringRedisTemplate redis;private final String prefix;private final int issueLimit,startLimit,window,ttl;
    public HelperJobOtpGuard(StringRedisTemplate redis,HelperMobileProperties properties,
            @Value("${helper.workflows.otp.issue-rate-limit:3}")int issueLimit,@Value("${helper.workflows.otp.start-rate-limit:10}")int startLimit,
            @Value("${helper.workflows.otp.rate-window-seconds:60}")int window,@Value("${helper.workflows.otp.ttl-seconds:300}")int ttl){
        if(issueLimit<1||issueLimit>20||startLimit<1||startLimit>60||window<10||window>3600||ttl<30||ttl>900)throw new IllegalArgumentException("Invalid Helper job OTP security limits");
        this.redis=redis;this.prefix=properties.redisKeyPrefix();this.issueLimit=issueLimit;this.startLimit=startLimit;this.window=window;this.ttl=ttl;
    }
    public Duration ttl(){return Duration.ofSeconds(ttl);}
    public void check(long actor,long booking,boolean issuing){
        check(actor,booking,issuing,0);
    }
    public void check(long actor,long booking,boolean issuing,int generation){
        final Long result;
        try{result=redis.execute(LIMIT,List.of(prefix+"job-otp:"+(issuing?"issue:":"start:")+actor+":"+booking+(generation==0?"":":"+generation)),Integer.toString(issuing?issueLimit:startLimit),Integer.toString(window));}
        catch(RuntimeException unavailable){throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_LIMIT_UNAVAILABLE","Job code verification is temporarily unavailable");}
        if(result==null)throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_LIMIT_UNAVAILABLE","Job code verification is temporarily unavailable");
        if(result<0)throw new RateLimited((int)-result.longValue());
    }
    public static class RateLimited extends ApiException {
        private final int retryAfterSeconds;
        public RateLimited(int seconds){super(HttpStatus.TOO_MANY_REQUESTS,"JOB_OTP_RATE_LIMITED","Wait before requesting or submitting another job code");this.retryAfterSeconds=seconds;}
        public int retryAfterSeconds(){return retryAfterSeconds;}
    }
}
