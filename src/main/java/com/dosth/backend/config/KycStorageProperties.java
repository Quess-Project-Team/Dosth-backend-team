package com.dosth.backend.config;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
@Component
@ConfigurationProperties(prefix="kyc.storage")
public class KycStorageProperties {
    private String root="uploads/kyc";
    private long maxFileBytes=5L*1024*1024;
    private long maxPixels=20_000_000;
    private int retiredRetentionDays=30;
    private Set<String> allowedMediaTypes=Set.of("image/jpeg","image/png");
    public String getRoot(){return root;} public void setRoot(String v){root=v;}
    public long getMaxFileBytes(){return maxFileBytes;} public void setMaxFileBytes(long v){maxFileBytes=v;}
    public long getMaxPixels(){return maxPixels;} public void setMaxPixels(long v){maxPixels=v;}
    public int getRetiredRetentionDays(){return retiredRetentionDays;} public void setRetiredRetentionDays(int v){retiredRetentionDays=v;}
    public Set<String> getAllowedMediaTypes(){return allowedMediaTypes;} public void setAllowedMediaTypes(Set<String> v){allowedMediaTypes=Set.copyOf(v);}
}
