package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Encrypted, expiring display copy. PostgreSQL ownership, verifier and expiry remain authoritative. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperJobOtpVault {
    private final StringRedisTemplate redis;
    private final String prefix;
    private final Clock clock;
    private final SecretKeySpec key;
    private final SecureRandom random=new SecureRandom();
    public HelperJobOtpVault(StringRedisTemplate redis,HelperMobileProperties properties,
            @Qualifier("helperMobileClock") Clock clock,
            @Value("${helper.workflows.otp.encryption-key:${admin.totp-encryption-key}}") String encoded) {
        this.redis=redis;this.prefix=properties.redisKeyPrefix()+"job-otp:display:";this.clock=clock;
        try {
            byte[] master=Base64.getDecoder().decode(encoded);
            if(master.length!=32)throw new IllegalArgumentException();
            Mac derive=Mac.getInstance("HmacSHA256");derive.init(new SecretKeySpec(master,"HmacSHA256"));
            this.key=new SecretKeySpec(derive.doFinal("dosth:job-otp:display:v1".getBytes(StandardCharsets.UTF_8)),"AES");
        } catch(Exception e) {throw new IllegalArgumentException("Job OTP encryption requires a Base64 32-byte key");}
    }
    public void store(long booking,String verifier,String code,Instant expiry) {
        try {
            Duration ttl=Duration.between(clock.instant(),expiry);
            if(ttl.isNegative()||ttl.isZero())throw new IllegalArgumentException();
            byte[] nonce=new byte[12];random.nextBytes(nonce);
            Cipher cipher=cipher(Cipher.ENCRYPT_MODE,nonce,booking,verifier);
            byte[] encrypted=cipher.doFinal(code.getBytes(StandardCharsets.US_ASCII));
            String value=Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length+encrypted.length).put(nonce).put(encrypted).array());
            redis.opsForValue().set(storageKey(booking,verifier),value,ttl);
        }catch(Exception e){throw unavailable();}
    }
    public String read(long booking,String verifier) {
        try {
            String value=redis.opsForValue().get(storageKey(booking,verifier));
            if(value==null)throw unavailable();
            ByteBuffer bytes=ByteBuffer.wrap(Base64.getDecoder().decode(value));
            if(bytes.remaining()!=34)throw unavailable(); // 12-byte nonce, six digits, 16-byte tag.
            byte[] nonce=new byte[12];bytes.get(nonce);byte[] encrypted=new byte[bytes.remaining()];bytes.get(encrypted);
            String code=new String(cipher(Cipher.DECRYPT_MODE,nonce,booking,verifier).doFinal(encrypted),StandardCharsets.US_ASCII);
            if(!code.matches("[0-9]{6}"))throw unavailable();
            return code;
        }catch(Exception e){throw unavailable();}
    }
    /** Delete only the committed verifier's display copy; rollback retains the active code. */
    public void invalidateAfterCommit(long booking,String verifier){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("OTP invalidation requires a transaction");
        final String storage;
        try{storage=storageKey(booking,verifier);}catch(Exception failure){throw unavailable();}
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization(){
                @Override public void afterCommit(){redis.delete(storage);}
            });
    }
    private Cipher cipher(int mode,byte[] nonce,long booking,String verifier)throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(mode,key,new GCMParameterSpec(128,nonce));
        cipher.updateAAD(("job-otp:v1:"+booking+":"+verifier).getBytes(StandardCharsets.UTF_8));return cipher;
    }
    String storageKey(long booking,String verifier)throws Exception {
        return prefix+booking+":"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8)));
    }
    private ApiException unavailable(){return new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_DISPLAY_UNAVAILABLE","The active job code cannot be retrieved; retry or explicitly regenerate it");}
}
