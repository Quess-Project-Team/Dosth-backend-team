package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ScheduledReadinessDecisionTest {
    private final Instant now=Instant.parse("2027-01-10T11:30:00Z");
    private final Instant start=Instant.parse("2027-01-10T12:00:00Z");

    @Test void requiresReconfirmationAndAllEligibilitySignals() {
        assertThat(assess(false,true,true,true,100,null).assessment()).isEqualTo("RECONFIRMATION_NOT_CONFIRMED");
        assertThat(assess(true,false,true,true,100,null).assessment()).isEqualTo("HELPER_INELIGIBLE");
        assertThat(assess(true,true,false,false,100,null).assessment()).isEqualTo("HELPER_OFFLINE");
        assertThat(assess(true,true,true,false,100,null).assessment()).isEqualTo("LOCATION_STALE");
    }

    @Test void proximityOnlyIsExplicitWhenNoRoadEtaIsAvailable() {
        var result=assess(true,true,true,true,999,null);
        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.assessment()).isEqualTo("PROXIMITY_ONLY");
    }

    @Test void rejectsOutsideRadiusAndRoadEtaThatMissesServiceStart() {
        assertThat(assess(true,true,true,true,1001,null).assessment()).isEqualTo("OUTSIDE_PROXIMITY");
        assertThat(assess(true,true,true,true,500,1801d).assessment()).isEqualTo("ROUTE_ETA_AFTER_START");
    }

    @Test void permitsRouteEtaExactlyAtStartAndBoundsReplacementAtServiceStart() {
        var result=assess(true,true,true,true,500,1800d);
        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.assessment()).isEqualTo("ROAD_ETA");
        var atStart=ScheduledReadinessDecision.assess(true,true,true,true,500,1000,null,start,start);
        assertThat(atStart.assessment()).isEqualTo("SERVICE_START_REACHED");
        assertThat(atStart.replacementRequired()).isTrue();
    }

    private ScheduledReadinessDecision.Decision assess(boolean reconfirmed,boolean eligible,boolean online,boolean fresh,
            double distance,Double eta) {
        return ScheduledReadinessDecision.assess(reconfirmed,eligible,online,fresh,distance,1000,eta,now,start);
    }
}
