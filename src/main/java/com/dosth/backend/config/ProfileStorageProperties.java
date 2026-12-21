package com.dosth.backend.config;

import jakarta.annotation.PostConstruct;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Configuration properties for profile picture validation and storage backends. */
@Component
@ConfigurationProperties(prefix = "profile.storage")
public class ProfileStorageProperties {

    private String provider = "local";
    private String root = "uploads/profile-pictures";
    private long maxFileBytes = 5L * 1024 * 1024;
    private int maxWidth = 4096;
    private int maxHeight = 4096;
    private long maxPixels = 16_000_000L;
    private int outputSize = 512;
    private Set<String> allowedMediaTypes = Set.of("image/jpeg", "image/png");

    @PostConstruct
    public void validate() {
        if (provider == null || provider.isBlank()
                || root == null || root.isBlank()
                || maxFileBytes < 1 || maxFileBytes > 20L * 1024 * 1024
                || maxWidth < 1 || maxWidth > 8192
                || maxHeight < 1 || maxHeight > 8192
                || maxPixels < 1 || maxPixels > 32_000_000L
                || outputSize < 32 || outputSize > 2048
                || allowedMediaTypes == null || allowedMediaTypes.isEmpty()) {
            throw new IllegalArgumentException("Invalid profile storage configuration");
        }
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getRoot() {
        return root;
    }

    public void setRoot(String root) {
        this.root = root;
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public void setMaxFileBytes(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes;
    }

    public int getMaxWidth() {
        return maxWidth;
    }

    public void setMaxWidth(int maxWidth) {
        this.maxWidth = maxWidth;
    }

    public int getMaxHeight() {
        return maxHeight;
    }

    public void setMaxHeight(int maxHeight) {
        this.maxHeight = maxHeight;
    }

    public long getMaxPixels() {
        return maxPixels;
    }

    public void setMaxPixels(long maxPixels) {
        this.maxPixels = maxPixels;
    }

    public int getOutputSize() {
        return outputSize;
    }

    public void setOutputSize(int outputSize) {
        this.outputSize = outputSize;
    }

    public Set<String> getAllowedMediaTypes() {
        return allowedMediaTypes;
    }

    public void setAllowedMediaTypes(Set<String> allowedMediaTypes) {
        this.allowedMediaTypes = Set.copyOf(allowedMediaTypes);
    }
}
