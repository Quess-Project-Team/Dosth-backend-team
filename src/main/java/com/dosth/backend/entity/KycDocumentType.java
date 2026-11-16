package com.dosth.backend.entity;
import java.util.Locale;
public enum KycDocumentType {
    GOVERNMENT_ID_FRONT, GOVERNMENT_ID_BACK, ADDRESS_PROOF, SELFIE_WITH_ID;
    public String directory() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
}
