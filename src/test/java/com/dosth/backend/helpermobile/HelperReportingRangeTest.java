package com.dosth.backend.helpermobile;

import com.dosth.backend.service.HelperReportingRange;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class HelperReportingRangeTest {
    private final Clock clock=Clock.fixed(Instant.parse("2026-11-18T20:00:00Z"),ZoneOffset.UTC);
    @Test void namedPeriodsUseReturnedTimezoneAndIsoCalendarWeek(){
        var today=HelperReportingRange.resolve(null,null,"TODAY","Asia/Kolkata",clock);
        assertThat(today.from()).isEqualTo(LocalDate.parse("2026-11-19"));assertThat(today.to()).isEqualTo(today.from());
        var week=HelperReportingRange.resolve(null,null,"WEEK","UTC",clock);assertThat(week.from().getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);assertThat(week.to()).isEqualTo(week.from().plusDays(6));
        var month=HelperReportingRange.resolve(null,null,"MONTH","UTC",clock);assertThat(month.from()).isEqualTo(LocalDate.parse("2026-11-01"));assertThat(month.to()).isEqualTo(LocalDate.parse("2026-11-30"));
    }
    @Test void calendarDayPreservesDaylightSavingBoundary(){
        var range=HelperReportingRange.resolve(LocalDate.parse("2026-03-08"),LocalDate.parse("2026-03-08"),null,"America/New_York",clock);
        assertThat(Duration.between(range.start(),range.endExclusive())).isEqualTo(Duration.ofHours(23));
    }
}
