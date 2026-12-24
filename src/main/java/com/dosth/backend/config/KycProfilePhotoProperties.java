package com.dosth.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Controls rollout of the fifth KYC document for newly created applications. */
@Component
@ConfigurationProperties(prefix = "kyc.profile-photo")
public class KycProfilePhotoProperties {

    private boolean requireForNewApplications;

    public boolean isRequireForNewApplications() {
        return requireForNewApplications;
    }

    public void setRequireForNewApplications(boolean requireForNewApplications) {
        this.requireForNewApplications = requireForNewApplications;
    }
}
