package com.dosth.backend.helpermobile;

import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.service.*;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Discovery regression using real selection code; spatial/availability integration is tested separately. */
class HelperCandidateSelectionTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final HelperEligibilityService eligibility=mock(HelperEligibilityService.class);
    private final HelperMobilePresenceStore presence=mock(HelperMobilePresenceStore.class);
    private final Instant now=Instant.parse("2026-12-07T00:00:00Z");
    private final HelperMobileProperties properties=new HelperMobileProperties(Duration.ofSeconds(120),Duration.ofSeconds(60),
        Duration.ofSeconds(30),"dosth:helper-mobile:");
    private final HelperNearbyService nearby=new HelperNearbyService(jdbc,eligibility,presence,properties,Clock.fixed(now,ZoneOffset.UTC));
    private final List<Integer> pageSizes=new ArrayList<>(),spatialSizes=new ArrayList<>(),availabilitySizes=new ArrayList<>();
    private boolean tiedDistances;

    @ParameterizedTest @ValueSource(ints={0,100,101,251,601})
    void scansFinitePagesAndKeepsGlobalRanking(int count)throws Exception{
        seed(count);
        var result=nearby.search(1,20,85,5000,10,Set.of(),ids->{availabilitySizes.add(ids.size());return Set.copyOf(ids);});
        assertThat(result).extracting(HelperNearbyService.Candidate::helperId)
            .containsExactlyElementsOf(java.util.stream.LongStream.iterate(count,n->n>Math.max(0,count-10),n->n-1).boxed().toList());
        assertThat(pageSizes).allMatch(size->size<=250);
        assertThat(spatialSizes).allMatch(size->size<=250);
        assertThat(availabilitySizes).allMatch(size->size<=250);
        assertThat(result.size()).isLessThanOrEqualTo(10);
    }

    @Test void discoversCandidate101AfterFirstHundredUnavailable()throws Exception{
        seed(101);
        var result=nearby.search(1,20,85,5000,10,Set.of(),ids->ids.stream().filter(id->id==101).collect(java.util.stream.Collectors.toSet()));
        assertThat(result).extracting(HelperNearbyService.Candidate::helperId).containsExactly(101L);
    }

    @Test void previousOffersAreExcludedBeforeEligibilityAndAvailability()throws Exception{
        seed(101);
        Set<Long> excluded=java.util.stream.LongStream.rangeClosed(1,100).boxed().collect(java.util.stream.Collectors.toSet());
        assertThat(nearby.search(1,20,85,5000,10,excluded)).extracting(HelperNearbyService.Candidate::helperId).containsExactly(101L);
        verify(eligibility,times(1)).check(anyLong());
        verify(presence,times(1)).read(anyLong(),eq(now));
    }

    @Test void unavailablePopulationIsExhaustedAcrossAllPages()throws Exception{
        seed(601);
        assertThat(nearby.search(1,20,85,5000,10,Set.of(),ids->{availabilitySizes.add(ids.size());return Set.of();})).isEmpty();
        assertThat(availabilitySizes).containsExactly(250,250,101);
    }

    @Test void mixedConflictsAndExclusionsAcrossPagesPreserveGlobalOrder()throws Exception{
        seed(601);
        assertThat(nearby.search(1,20,85,5000,3,Set.of(601L,600L),ids->ids.stream().filter(id->id%2==1).collect(java.util.stream.Collectors.toSet())))
            .extracting(HelperNearbyService.Candidate::helperId).containsExactly(599L,597L,595L);
    }

    @Test void equalDistanceAndReputationUsesStableIdentityAcrossPages()throws Exception{
        tiedDistances=true;seed(251);
        assertThat(nearby.search(1,20,85,5000,3,Set.of())).extracting(HelperNearbyService.Candidate::helperId).containsExactly(1L,2L,3L);
    }

    @Test void currentEligibilityAndFreshPresenceAreRequiredBeforeAvailability()throws Exception{
        seed(4);
        when(eligibility.check(1)).thenReturn(new HelperEligibilityService.Eligibility(false,List.of("HELPER_NOT_APPROVED")));
        when(presence.read(2,now)).thenReturn(new HelperMobilePresenceStore.Presence(false,null,null));
        when(presence.read(3,now)).thenReturn(new HelperMobilePresenceStore.Presence(true,now.plusSeconds(60),new Location(20d,85d,5d,now.minusSeconds(60),now,now)));
        assertThat(nearby.search(1,20,85,5000,10,Set.of())).extracting(HelperNearbyService.Candidate::helperId).containsExactly(4L);
        assertThat(spatialSizes).containsExactly(1);
    }

    @SuppressWarnings("unchecked")
    private void seed(int count)throws Exception{
        when(jdbc.queryForObject(anyString(),eq(Long.class))).thenReturn((long)count);
        when(eligibility.check(anyLong())).thenReturn(new HelperEligibilityService.Eligibility(true,List.of()));
        when(presence.read(anyLong(),eq(now))).thenReturn(new HelperMobilePresenceStore.Presence(true,now.plusSeconds(60),
            new Location(20d,85d,5d,now,now,now.plusSeconds(60))));
        doAnswer(call->{
            String sql=call.getArgument(0);RowMapper<Object> mapper=call.getArgument(1);
            Object[] args=Arrays.copyOfRange(call.getArguments(),2,call.getArguments().length);
            List<Object> rows=new ArrayList<>();
            if(sql.contains("ORDER BY h.user_id LIMIT")){
                long after=((Number)args[2]).longValue();
                for(long id=after+1;id<=Math.min(count,after+250);id++){
                    var row=mock(ResultSet.class);when(row.getLong(1)).thenReturn(id);rows.add(mapper.mapRow(row,rows.size()));
                }
                pageSizes.add(rows.size());
            }else{
                int size=(args.length-3)/3;spatialSizes.add(size);
                for(int index=0;index<size;index++){
                    long id=((Number)args[index*3]).longValue();var row=mock(ResultSet.class);
                    when(row.getLong(1)).thenReturn(id);when(row.getDouble(2)).thenReturn(tiedDistances?0d:(double)(count-id));
                    when(row.getInt(4)).thenReturn(1);when(row.getBigDecimal(3)).thenReturn(BigDecimal.ONE);
                    when(row.getBigDecimal(5)).thenReturn(BigDecimal.ONE);rows.add(mapper.mapRow(row,index));
                }
            }
            return rows;
        }).when(jdbc).query(anyString(),any(RowMapper.class),any(Object[].class));
    }
}
