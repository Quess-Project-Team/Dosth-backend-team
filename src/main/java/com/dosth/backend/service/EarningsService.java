package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperEarningsResponse;
import com.dosth.backend.dto.HelperLedgerEntryResponse;
import java.math.BigDecimal;
import java.time.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Canonical posted ledger projection. No billing, payment mutation or bank-settlement inference. */
@Service
public class EarningsService {
    private static final String FROM="""
        FROM ledger_entries l JOIN payments p ON p.id=l.payment_id AND p.booking_id=l.booking_id
        LEFT JOIN LATERAL (
            SELECT max(amount) FILTER(WHERE entry_type='CUSTOMER_PAYMENT') gross,
                   max(amount) FILTER(WHERE entry_type='PLATFORM_COMMISSION') commission,
                   max(amount) FILTER(WHERE entry_type='GATEWAY_FEE') fee,
                   max(amount) FILTER(WHERE entry_type='GATEWAY_FEE_TAX') tax
            FROM ledger_entries d WHERE d.payment_id=l.payment_id
        ) split ON true
        WHERE l.beneficiary='HELPER' AND l.user_id=:helper
        AND (CAST(:booking AS bigint) IS NULL OR l.booking_id=:booking)
        AND (CAST(:start AS timestamptz) IS NULL OR l.created_at>=:start)
        AND (CAST(:end AS timestamptz) IS NULL OR l.created_at<:end)
        """;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final String defaultCurrency;
    @Autowired public EarningsService(JdbcTemplate jdbc,@Qualifier("helperMobileClock") Clock clock,
            @Value("${payment.gateway.currency:INR}") String defaultCurrency){
        this.jdbc=new NamedParameterJdbcTemplate(jdbc);this.clock=clock;this.defaultCurrency=defaultCurrency;
    }
    public EarningsService(JdbcTemplate jdbc){this(jdbc,Clock.systemUTC(),"INR");}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public HelperEarningsResponse getHelperEarnings(Long helper,int page,int size){return query(helper,null,page,size,HelperReportingRange.resolve(null,null,"ALL","UTC",clock));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public HelperEarningsResponse getHelperEarnings(Long helper,int page,int size,LocalDate from,LocalDate to,String period,String zone){
        return query(helper,null,page,size,HelperReportingRange.resolve(from,to,period,zone,clock));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public HelperEarningsResponse getBookingEarnings(Long helper,Long booking){return query(helper,booking,0,100,HelperReportingRange.resolve(null,null,"ALL","UTC",clock));}
    private HelperEarningsResponse query(Long helper,Long booking,int page,int size,HelperReportingRange range){
        if(helper==null||helper<=0)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_HELPER","A valid Helper identity is required");
        int safePage=Math.max(0,page),safeSize=Math.min(100,Math.max(1,size));
        var args=new MapSqlParameterSource().addValue("helper",helper).addValue("booking",booking)
            .addValue("start",range.start()).addValue("end",range.endExclusive()).addValue("limit",safeSize).addValue("offset",(long)safePage*safeSize);
        var totals=jdbc.queryForMap("""
            SELECT count(*) entries,count(DISTINCT l.booking_id) jobs,COALESCE(sum(l.amount),0) net,
                count(DISTINCT p.currency) currencies,min(p.currency) currency,
                COALESCE(sum(split.gross) FILTER(WHERE l.entry_type='HELPER_EARNING'),0) gross,
                COALESCE(sum(split.commission) FILTER(WHERE l.entry_type='HELPER_EARNING'),0) commission,
                COALESCE(sum(split.fee) FILTER(WHERE l.entry_type='HELPER_EARNING'),0) fee,
                COALESCE(sum(split.tax) FILTER(WHERE l.entry_type='HELPER_EARNING'),0) tax,
                COALESCE(sum(l.amount) FILTER(WHERE l.entry_type='ADJUSTMENT'),0) adjustment,
                count(*) FILTER(WHERE l.entry_type='HELPER_EARNING' AND (split.gross IS NULL OR split.commission IS NULL
                    OR split.fee IS NULL OR split.tax IS NULL OR l.amount<>split.gross-split.commission-split.fee-split.tax)) invalid
            """+FROM,args);
        if(((Number)totals.get("currencies")).intValue()>1)throw new ApiException(HttpStatus.CONFLICT,"EARNINGS_CURRENCY_MISMATCH","Select a reconciled single-currency ledger before aggregating earnings");
        if(((Number)totals.get("invalid")).longValue()>0)throw new ApiException(HttpStatus.CONFLICT,"EARNINGS_LEDGER_INCONSISTENT","Posted earning components require reconciliation");
        var entries=jdbc.query("SELECT l.id,l.booking_id,l.payment_id,l.amount,l.created_at,l.entry_type,p.currency,p.status::text,split.gross,split.commission,split.fee,split.tax "+FROM+
            " ORDER BY l.created_at DESC,l.id DESC LIMIT :limit OFFSET :offset",args,(r,n)->{
                boolean earning=r.getString("entry_type").equals("HELPER_EARNING");
                BigDecimal commission=earning?r.getBigDecimal("commission"):null,fee=earning?r.getBigDecimal("fee"):null,tax=earning?r.getBigDecimal("tax"):null;
                return new HelperLedgerEntryResponse(r.getLong("id"),r.getLong("booking_id"),r.getLong("payment_id"),r.getBigDecimal("amount"),
                    r.getObject("created_at",OffsetDateTime.class).toInstant(),r.getString("currency").trim(),r.getString("entry_type"),earning?r.getBigDecimal("gross"):null,
                    commission,fee,tax,earning?commission.add(fee).add(tax):null,r.getString("status"));
            });
        long total=((Number)totals.get("entries")).longValue();
        BigDecimal commission=(BigDecimal)totals.get("commission"),fee=(BigDecimal)totals.get("fee"),tax=(BigDecimal)totals.get("tax");
        return new HelperEarningsResponse((BigDecimal)totals.get("net"),((Number)totals.get("jobs")).intValue(),entries,safePage,safeSize,total,
            (int)Math.min(Integer.MAX_VALUE,(total+safeSize-1)/safeSize),totals.get("currency")==null?defaultCurrency:totals.get("currency").toString().trim(),
            (BigDecimal)totals.get("gross"),commission,fee,tax,commission.add(fee).add(tax),(BigDecimal)totals.get("adjustment"),
            "PAYMENT_LEDGER","NOT_TRACKED","LEDGER_CREATED_AT",range.from(),range.to(),range.zone().getId(),range.period(),clock.instant());
    }
}
