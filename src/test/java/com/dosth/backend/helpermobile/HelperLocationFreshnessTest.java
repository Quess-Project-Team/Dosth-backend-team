package com.dosth.backend.helpermobile;

import static org.assertj.core.api.Assertions.assertThat;

import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.service.HelperLocationFreshness;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class HelperLocationFreshnessTest {
    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private final HelperMobileProperties properties = new HelperMobileProperties(
            Duration.ofSeconds(120), Duration.ofSeconds(120), Duration.ofSeconds(30),
            "dosth:helper-mobile:", Duration.ofSeconds(60));

    @Test
    void defaultsAndAgeAndClockSkewBoundariesWorkAsSpecified() {
        assertThat(HelperLocationFreshness.isFresh(NOW.minusSeconds(5), NOW, properties)).isTrue();
        assertThat(HelperLocationFreshness.isFresh(NOW.plusSeconds(59), NOW, properties)).isTrue();
        assertThat(HelperLocationFreshness.isFresh(NOW.plusSeconds(60), NOW, properties)).isTrue();
        assertThat(HelperLocationFreshness.isFresh(NOW.plusSeconds(61), NOW, properties)).isFalse();
        assertThat(HelperLocationFreshness.isFresh(NOW.minusSeconds(119), NOW, properties)).isTrue();
        assertThat(HelperLocationFreshness.isFresh(NOW.minusSeconds(120), NOW, properties)).isFalse();
        assertThat(HelperLocationFreshness.isFresh(NOW.minusSeconds(121), NOW, properties)).isFalse();
    }

    @Test
    void futureTimestampNeverExtendsFreshnessBeyondNowPlusMaxAge() {
        Instant skewed = NOW.plusSeconds(59);
        Instant freshUntil = HelperLocationFreshness.freshUntil(skewed, NOW, properties.locationMaxAge());
        assertThat(freshUntil).isEqualTo(NOW.plusSeconds(120));

        Location location = new Location(20.0, 85.0, 5.0, skewed, NOW, freshUntil);
        assertThat(HelperLocationFreshness.isFresh(location, NOW, properties)).isTrue();

        // Once 120 seconds pass from NOW, freshUntil expires even though capturedAt was +59s.
        Instant later = NOW.plusSeconds(120);
        assertThat(HelperLocationFreshness.isFresh(location, later, properties)).isFalse();

        // Even if a stored Location carried an inflated freshUntil, timestamps beyond skew are rejected.
        Location beyondSkew = new Location(20.0, 85.0, 5.0, NOW.plusSeconds(61), NOW, NOW.plusSeconds(181));
        assertThat(HelperLocationFreshness.isFresh(beyondSkew, NOW, properties)).isFalse();
    }
}
