package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/** Calendar reporting only; never changes service duration, prices or payment state. */
public record HelperReportingRange(LocalDate from,LocalDate to,ZoneId zone,String period) {
    public static HelperReportingRange resolve(LocalDate from,LocalDate to,String period,String zone,Clock clock){
        try{
            ZoneId reportingZone=ZoneId.of(zone==null?"UTC":zone);
            String selected=period==null?(from==null&&to==null?"ALL":"CUSTOM"):period.toUpperCase(Locale.ROOT);
            if(!java.util.Set.of("CUSTOM","ALL","TODAY","WEEK","MONTH").contains(selected))throw new IllegalArgumentException();
            if(!selected.equals("CUSTOM")&&(from!=null||to!=null))throw new IllegalArgumentException();
            LocalDate today=LocalDate.now(clock.withZone(reportingZone));
            switch(selected){
                case "TODAY" -> {from=today;to=today;}
                case "WEEK" -> {from=today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));to=from.plusDays(6);}
                case "MONTH" -> {from=today.withDayOfMonth(1);to=today.with(TemporalAdjusters.lastDayOfMonth());}
                default -> {}
            }
            if(from!=null&&(from.getYear()<1||from.getYear()>9999)||to!=null&&(to.getYear()<1||to.getYear()>9998)
                    ||from!=null&&to!=null&&from.isAfter(to))throw new IllegalArgumentException();
            return new HelperReportingRange(from,to,reportingZone,selected);
        }catch(DateTimeException|IllegalArgumentException error){
            throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REPORTING_RANGE","Use a valid timezone and either a supported period or an ordered ISO date range");
        }
    }
    public OffsetDateTime start(){return from==null?null:from.atStartOfDay(zone).toOffsetDateTime();}
    public OffsetDateTime endExclusive(){return to==null?null:to.plusDays(1).atStartOfDay(zone).toOffsetDateTime();}
}
