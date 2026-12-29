package com.dosth.backend.service;

import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;

/** Deterministic, explainable scheduled ranking over observed availability and marketplace records. */
public final class ScheduledHelperRanker {
    public record Evidence(long helperId, boolean availabilityConfigured, BigDecimal customerRating,
            long verifiedRatingCount, BigDecimal acceptancePercent, long decidedOfferCount) {}
    public record Ranked(long helperId, BigDecimal availabilityScore, BigDecimal ratingScore,
            BigDecimal acceptanceScore, BigDecimal totalScore) {}

    private static final BigDecimal NEUTRAL = new BigDecimal("0.5");
    private ScheduledHelperRanker() {}

    public static List<Ranked> rank(List<Evidence> evidence, ScheduledFulfilmentProperties policy) {
        return evidence.stream().map(item -> score(item, policy))
                .sorted(Comparator.comparing(Ranked::totalScore).reversed().thenComparingLong(Ranked::helperId))
                .toList();
    }

    public static Ranked score(Evidence evidence, ScheduledFulfilmentProperties policy) {
        BigDecimal availability = evidence.availabilityConfigured() ? BigDecimal.ONE : NEUTRAL;
        BigDecimal rating = evidence.customerRating() == null || evidence.verifiedRatingCount() <= 0
                || evidence.customerRating().compareTo(BigDecimal.ONE) < 0
                || evidence.customerRating().compareTo(BigDecimal.valueOf(5)) > 0
                ? NEUTRAL : evidence.customerRating().subtract(BigDecimal.ONE).divide(BigDecimal.valueOf(4), 8, RoundingMode.HALF_UP);
        BigDecimal acceptance = evidence.acceptancePercent() == null || evidence.decidedOfferCount() <= 0
                || evidence.acceptancePercent().signum() < 0 || evidence.acceptancePercent().compareTo(BigDecimal.valueOf(100)) > 0
                ? NEUTRAL : evidence.acceptancePercent().movePointLeft(2);
        BigDecimal total = availability.multiply(policy.availabilityWeight())
                .add(rating.multiply(policy.ratingWeight()))
                .add(acceptance.multiply(policy.acceptanceWeight())).setScale(8, RoundingMode.HALF_UP);
        return new Ranked(evidence.helperId(),availability,rating,acceptance,total);
    }
}
