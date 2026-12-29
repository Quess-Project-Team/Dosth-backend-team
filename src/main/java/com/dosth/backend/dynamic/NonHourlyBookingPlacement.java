package com.dosth.backend.dynamic;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingDetailResponse;
import com.dosth.backend.repository.CustomerBookingRepository;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.dosth.backend.service.HelperDispatchService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import static com.dosth.backend.dynamic.ServiceConfigurationValidator.require;

/** Uses real execution duration for reservations; never converts money into fictional hours/rates. */
@Service
public class NonHourlyBookingPlacement {
 private final CustomerBookingRepository bookings;
 private final CustomerCatalogRepository catalog;
 private final ObjectProvider<HelperDispatchService> dispatch;
 private final Environment env;
 public NonHourlyBookingPlacement(CustomerBookingRepository bookings,CustomerCatalogRepository catalog,ObjectProvider<HelperDispatchService> dispatch,Environment env){this.bookings=bookings;this.catalog=catalog;this.dispatch=dispatch;this.env=env;}
 @Transactional(propagation=Propagation.MANDATORY)
 public CustomerBookingDetailResponse create(long customer,BookingQuoteService.Quote quote,JsonNode context,JsonNode definition){
  if(!env.getProperty("dynamic.booking.non-hourly-lifecycle-approved",Boolean.class,false)
    ||!"QUOTED_TOTAL".equals(env.getProperty("dynamic.booking.non-hourly-commission-basis"))
    ||!"DISABLED".equals(env.getProperty("dynamic.booking.non-hourly-overtime-policy"))
    ||!"PRE_SERVICE_NO_CHARGE".equals(env.getProperty("dynamic.booking.non-hourly-cancellation-policy"))
    ||!"MANUAL_REVIEW".equals(env.getProperty("dynamic.booking.non-hourly-refund-policy")))
   throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"NON_HOURLY_LIFECYCLE_UNAPPROVED","Explicit financial and execution policies required");
  JsonNode duration=definition.path("executionDurationHours");
  require(duration.isNumber()&&duration.decimalValue().compareTo(new BigDecimal("0.5"))>=0&&duration.decimalValue().compareTo(new BigDecimal("24"))<=0&&duration.decimalValue().remainder(new BigDecimal("0.5")).signum()==0,"Approved half-hour execution duration required");
  var rate=catalog.getCategoryFormConfig(quote.categoryId()).orElseThrow(()->new ApiException(HttpStatus.CONFLICT,"QUOTE_STALE","Category unavailable"));
  var scheduled=context.path("scheduledAt").isTextual()?Instant.parse(context.path("scheduledAt").asText()).atOffset(ZoneOffset.UTC):null;
  if(scheduled!=null&&!scheduled.isAfter(OffsetDateTime.now()))throw new ApiException(HttpStatus.CONFLICT,"QUOTE_STALE","Scheduled time is no longer in the future");
  long id=bookings.insertBooking(customer,quote.categoryId(),quote.bookingMode(),context.path("addressText").asText().trim(),context.path("latitude").decimalValue(),context.path("longitude").decimalValue(),scheduled,duration.decimalValue(),rate.hourlyRate(),rate.minimumHours(),rate.commissionPercent(),BigDecimal.valueOf(quote.breakdown().totalMinor(),2),List.of(quote.taskId()));
  if(!"DIRECT".equals(quote.assignmentMode())&&env.getProperty("helper.workflows.automatic-dispatch",Boolean.class,false)){var service=dispatch.getIfAvailable();if(service!=null)service.request(id);}
  return bookings.findById(id).orElseThrow();
 }
}
