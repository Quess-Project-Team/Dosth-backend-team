package com.dosth.backend.catalog.media;

import java.time.Duration;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component @ConfigurationProperties("catalog.storage")
public class CatalogStorageProperties {
    private String root="uploads/catalog";
    private long maxFileBytes=5L*1024*1024, maxPixels=16_000_000;
    private int maxWidth=4096,maxHeight=4096,reconciliationBatchSize=100;
    private Duration orphanMinAge=Duration.ofHours(1);
    private boolean reconciliationEnabled=true;
    @PostConstruct public void validate() {
        if(root==null||root.isBlank()||maxFileBytes<1||maxFileBytes>20L*1024*1024||maxPixels<1||maxPixels>32_000_000
                ||maxWidth<1||maxWidth>8192||maxHeight<1||maxHeight>8192||reconciliationBatchSize<1||reconciliationBatchSize>1000
                ||orphanMinAge==null||orphanMinAge.isNegative())throw new IllegalArgumentException("Invalid catalog storage limits");
    }
    public String getRoot(){return root;} public void setRoot(String value){root=value;}
    public long getMaxFileBytes(){return maxFileBytes;} public void setMaxFileBytes(long value){maxFileBytes=value;}
    public long getMaxPixels(){return maxPixels;} public void setMaxPixels(long value){maxPixels=value;}
    public int getMaxWidth(){return maxWidth;} public void setMaxWidth(int value){maxWidth=value;}
    public int getMaxHeight(){return maxHeight;} public void setMaxHeight(int value){maxHeight=value;}
    public Duration getOrphanMinAge(){return orphanMinAge;} public void setOrphanMinAge(Duration value){orphanMinAge=value;}
    public int getReconciliationBatchSize(){return reconciliationBatchSize;} public void setReconciliationBatchSize(int value){reconciliationBatchSize=value;}
    public boolean isReconciliationEnabled(){return reconciliationEnabled;} public void setReconciliationEnabled(boolean value){reconciliationEnabled=value;}
}
