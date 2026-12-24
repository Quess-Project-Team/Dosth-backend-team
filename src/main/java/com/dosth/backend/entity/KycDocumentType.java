package com.dosth.backend.entity;
import java.util.Locale;
import java.util.Set;
public enum KycDocumentType {
    GOVERNMENT_ID_FRONT, GOVERNMENT_ID_BACK, ADDRESS_PROOF, SELFIE_WITH_ID, PROFILE_PHOTO;
    private static final Set<KycDocumentType> BOOKING_REQUIRED = Set.of(
        GOVERNMENT_ID_FRONT, GOVERNMENT_ID_BACK, ADDRESS_PROOF, SELFIE_WITH_ID
    );

    public String directory() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }

    /** The dedicated portrait is presentation data and never a booking eligibility requirement. */
    public static Set<KycDocumentType> bookingRequired() { return BOOKING_REQUIRED; }
}
