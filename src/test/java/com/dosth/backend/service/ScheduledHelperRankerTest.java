package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScheduledHelperRankerTest {
    private final com.dosth.backend.config.ScheduledFulfilmentProperties policy=
            com.dosth.backend.config.ScheduledFulfilmentProperties.defaults();

    @Test void appliesApprovedWeightsAndNeutralMissingHistory() {
        var ranked=ScheduledHelperRanker.score(new ScheduledHelperRanker.Evidence(1,false,null,0,null,0),policy);
        assertThat(ranked.availabilityScore()).isEqualByComparingTo("0.5");
        assertThat(ranked.ratingScore()).isEqualByComparingTo("0.5");
        assertThat(ranked.acceptanceScore()).isEqualByComparingTo("0.5");
        assertThat(ranked.totalScore()).isEqualByComparingTo("0.50000000");
    }

    @Test void ranksOnlyObservedInputsAndUsesStableHelperIdForTies() {
        var evidence=List.of(
                new ScheduledHelperRanker.Evidence(9,true,new BigDecimal("5.00"),1,new BigDecimal("100.00"),4),
                new ScheduledHelperRanker.Evidence(3,true,new BigDecimal("5.00"),1,new BigDecimal("100.00"),4),
                new ScheduledHelperRanker.Evidence(5,false,null,0,null,0));
        assertThat(ScheduledHelperRanker.rank(evidence,policy)).extracting(ScheduledHelperRanker.Ranked::helperId)
                .containsExactly(3L,9L,5L);
    }

    @Test void normalizesRatingAndAcceptanceToZeroThroughOne() {
        var ranked=ScheduledHelperRanker.score(new ScheduledHelperRanker.Evidence(1,true,new BigDecimal("1.00"),2,
                BigDecimal.ZERO,1),policy);
        assertThat(ranked.availabilityScore()).isEqualByComparingTo("1");
        assertThat(ranked.ratingScore()).isEqualByComparingTo("0");
        assertThat(ranked.acceptanceScore()).isEqualByComparingTo("0");
        assertThat(ranked.totalScore()).isEqualByComparingTo("0.40000000");
    }
}
