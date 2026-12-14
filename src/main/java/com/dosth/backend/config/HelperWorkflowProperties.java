package com.dosth.backend.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** No production dispatch/scheduling defaults: enabling requires an explicit reviewed policy. */
@ConfigurationProperties("helper.workflows")
public record HelperWorkflowProperties(@DefaultValue("false") boolean enabled,
        @DefaultValue("false") boolean policyApproved,
        @DefaultValue("0") double radiusMeters,@DefaultValue("0") int batchSize,
        @DefaultValue("0") int maxAttempts,@DefaultValue("0") double radiusExpansion,
        @DefaultValue("0s") Duration offerTimeout,@DefaultValue("0s") Duration travelBuffer,
        @DefaultValue("0s") Duration scheduledLeadTime,@DefaultValue("0s") Duration overtimeTimeout,
        @DefaultValue("120") int maxOvertimeMinutes,@DefaultValue("5") int otpMaxAttempts,
        @DefaultValue("false") boolean automaticDispatch,@DefaultValue Fanout fanout,@DefaultValue Lifecycle lifecycle,@DefaultValue Otp otp) {
    public record Otp(@DefaultValue("300s") Duration validity,@DefaultValue("60s") Duration regenerationCooldown,
            @DefaultValue("900s") Duration issuanceWindow,@DefaultValue("4") int maxIssuances){
        public Otp {
            if(validity==null||validity.isNegative()||validity.isZero()||validity.compareTo(Duration.ofMinutes(15))>0
                ||regenerationCooldown==null||regenerationCooldown.isNegative()||regenerationCooldown.isZero()
                ||issuanceWindow==null||issuanceWindow.compareTo(validity)<0||issuanceWindow.compareTo(Duration.ofHours(1))>0
                ||regenerationCooldown.compareTo(issuanceWindow)>0||maxIssuances<1||maxIssuances>10)
                throw new IllegalArgumentException("Invalid bounded job-code validity and regeneration policy");
        }
        static Otp defaults(){return new Otp(Duration.ofMinutes(5),Duration.ofSeconds(60),Duration.ofMinutes(15),4);}
    }
    public record Lifecycle(@DefaultValue("false") boolean enabled,@DefaultValue("false") boolean policyApproved,
            @DefaultValue("0") int maxReassignments,@DefaultValue("0s") Duration maxSearchDuration,
            @DefaultValue("0s") Duration delayWaiverThreshold,@DefaultValue("0") double arrivalRadiusMeters,
            @DefaultValue("0") double maxAccuracyMeters,@DefaultValue("0s") Duration maxLocationAge,
            @DefaultValue("0s") Duration noShowWait,@DefaultValue("0s") Duration freeCancellationWindow,
            @DefaultValue("0") java.math.BigDecimal assignedFee,@DefaultValue("0") java.math.BigDecimal enRouteFee,
            @DefaultValue("0") java.math.BigDecimal arrivedFee){
        public Lifecycle {
            if(enabled&&(!policyApproved||maxReassignments<0||maxReassignments>10||maxSearchDuration.isZero()||maxSearchDuration.isNegative()
                ||maxSearchDuration.compareTo(Duration.ofHours(1))>0||delayWaiverThreshold.isZero()||delayWaiverThreshold.isNegative()
                ||!Double.isFinite(arrivalRadiusMeters)||arrivalRadiusMeters<=0||arrivalRadiusMeters>1000
                ||!Double.isFinite(maxAccuracyMeters)||maxAccuracyMeters<=0||maxAccuracyMeters>1000
                ||maxLocationAge.isZero()||maxLocationAge.isNegative()||maxLocationAge.compareTo(Duration.ofMinutes(5))>0
                ||noShowWait.isZero()||noShowWait.isNegative()||freeCancellationWindow.isZero()||freeCancellationWindow.isNegative()
                ||assignedFee.signum()<0||enRouteFee.signum()<0||arrivedFee.signum()<0))
                throw new IllegalArgumentException("Lifecycle activation requires explicit approved bounded cancellation, search and arrival policy");
        }
        static Lifecycle disabled(){return new Lifecycle(false,false,0,Duration.ZERO,Duration.ZERO,0,0,Duration.ZERO,Duration.ZERO,Duration.ZERO,
                java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO,java.math.BigDecimal.ZERO);}
    }
    public record Fanout(@DefaultValue("false") boolean enabled,@DefaultValue("250") int pageSize){
        public Fanout {if(pageSize<1||pageSize>250)throw new IllegalArgumentException("Fan-out page size must be 1-250");}
    }
    public HelperWorkflowProperties(boolean enabled,boolean policyApproved,double radiusMeters,int batchSize,int maxAttempts,
            double radiusExpansion,Duration offerTimeout,Duration travelBuffer,Duration scheduledLeadTime,Duration overtimeTimeout,
            int maxOvertimeMinutes,int otpMaxAttempts,boolean automaticDispatch){
        this(enabled,policyApproved,radiusMeters,batchSize,maxAttempts,radiusExpansion,offerTimeout,travelBuffer,
            scheduledLeadTime,overtimeTimeout,maxOvertimeMinutes,otpMaxAttempts,automaticDispatch,new Fanout(false,250),Lifecycle.disabled(),Otp.defaults());
    }
    public HelperWorkflowProperties(boolean enabled,boolean policyApproved,double radiusMeters,int batchSize,int maxAttempts,
            double radiusExpansion,Duration offerTimeout,Duration travelBuffer,Duration scheduledLeadTime,Duration overtimeTimeout,
            int maxOvertimeMinutes,int otpMaxAttempts,boolean automaticDispatch,Fanout fanout){
        this(enabled,policyApproved,radiusMeters,batchSize,maxAttempts,radiusExpansion,offerTimeout,travelBuffer,scheduledLeadTime,overtimeTimeout,
            maxOvertimeMinutes,otpMaxAttempts,automaticDispatch,fanout,Lifecycle.disabled(),Otp.defaults());
    }
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public HelperWorkflowProperties {
        if(fanout==null)fanout=new Fanout(false,250);
        if(lifecycle==null)lifecycle=Lifecycle.disabled();
        if(otp==null)otp=Otp.defaults();
        if(lifecycle.enabled()&&(!enabled||!policyApproved||!fanout.enabled()||otpMaxAttempts!=5))
            throw new IllegalArgumentException("Lifecycle activation requires approved workflows, fan-out and five OTP verification attempts");
        if(enabled&&(!policyApproved||!Double.isFinite(radiusMeters)||radiusMeters<=0||radiusMeters>100_000||batchSize<1||batchSize>100
                ||maxAttempts<1||maxAttempts>10||!Double.isFinite(radiusExpansion)||radiusExpansion<1||radiusExpansion>5
                ||offerTimeout.isZero()||offerTimeout.isNegative()||offerTimeout.compareTo(Duration.ofMinutes(5))>0
                ||travelBuffer.isNegative()||scheduledLeadTime.isNegative()||overtimeTimeout.isZero()||overtimeTimeout.isNegative()
                ||maxOvertimeMinutes<30||maxOvertimeMinutes%30!=0||otpMaxAttempts<1||otpMaxAttempts>10)) {
            throw new IllegalArgumentException("Helper workflows require an explicit approved dispatch/scheduling policy");
        }
    }
}
