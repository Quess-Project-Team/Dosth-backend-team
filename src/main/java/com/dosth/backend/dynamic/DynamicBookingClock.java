package com.dosth.backend.dynamic;
import java.time.*;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;
@Component
public class DynamicBookingClock {
 private final Clock clock;
 public DynamicBookingClock(){this(Clock.systemUTC());}
 public DynamicBookingClock(Clock clock){this.clock=clock;}
 public Instant now(){return clock.instant().truncatedTo(ChronoUnit.MICROS);}
}
