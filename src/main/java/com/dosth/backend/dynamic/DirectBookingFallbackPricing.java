package com.dosth.backend.dynamic;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Authoritative fallback pricing resolver when no active published Service Configuration
 * exists for a category/task pair.
 */
@Service
public class DirectBookingFallbackPricing {
    public static final String SOURCE_SERVICE_CONFIGURATION = "SERVICE_CONFIGURATION";
    public static final String SOURCE_CATEGORY_RATE_FALLBACK = "CATEGORY_RATE_FALLBACK";
    public static final int FALLBACK_SCHEMA_VERSION = 1;
    public static final BigDecimal DEFAULT_MAX_HOURS = new BigDecimal("24");
    public static final BigDecimal DEFAULT_STEP_HOURS = new BigDecimal("0.5");

    public record PublishedState(boolean present, Long configurationId, Long revisionId,
            boolean supportsInstant, boolean supportsScheduled, int schemaVersion) {
        public PublishedState(boolean present, Long configurationId, Long revisionId,
                boolean supportsInstant, int schemaVersion) {
            this(present, configurationId, revisionId, supportsInstant, false, schemaVersion);
        }
    }

    public record ActiveRate(long id, BigDecimal hourlyRate, BigDecimal minimumHours,
            BigDecimal commissionPercent, Object effectiveFrom) {}

    private final JdbcTemplate jdbc;
    private final Environment environment;
    private final PaymentProperties payment;
    private final ObjectMapper json;

    public DirectBookingFallbackPricing(JdbcTemplate jdbc, Environment environment,
            PaymentProperties payment, ObjectMapper json) {
        this.jdbc = jdbc;
        this.environment = environment;
        this.payment = payment;
        this.json = json;
    }

    /** Returns the currently effective published configuration state, if one exists. */
    public PublishedState publishedState(long categoryId, long taskId, Instant now) {
        List<PublishedState> rows = jdbc.query("""
                SELECT sc.id AS configuration_id, r.id AS revision_id,
                       r.supports_instant, r.supports_scheduled, r.schema_version
                FROM service_configurations sc
                JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                    AND r.configuration_id=sc.id AND r.state='PUBLISHED'
                    AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                    AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                JOIN tasks t ON t.id=sc.task_id AND t.id=? AND t.category_id=? AND t.active
                JOIN categories c ON c.id=t.category_id AND c.active
                WHERE sc.active
                LIMIT 1
                """, (rs, n) -> new PublishedState(true, rs.getLong("configuration_id"),
                rs.getLong("revision_id"), rs.getBoolean("supports_instant"),
                rs.getBoolean("supports_scheduled"), rs.getInt("schema_version")),
                now.toString(), now.toString(), taskId, categoryId);
        return rows.isEmpty() ? new PublishedState(false, null, null, false, false, 0) : rows.getFirst();
    }

    /** True when an active published configuration exists and permits instant booking. */
    public boolean hasActivePublishedConfiguration(long categoryId, long taskId, Instant now) {
        return publishedState(categoryId, taskId, now).present();
    }

    /**
     * True when the task has no active published configuration AND has valid authoritative
     * hourly fallback pricing (category_rates + approved pricing policy + fee policy).
     */
    public boolean supportsInstantFallback(long categoryId, long taskId, Instant now) {
        if (!hasValidPricingPolicy()) return false;
        if (hasActivePublishedConfiguration(categoryId, taskId, now)) return false;
        return findActiveRate(categoryId, taskId, now).isPresent();
    }

    /** Scheduled fallback is available only when no effective published configuration exists. */
    public boolean supportsScheduledFallback(long categoryId, long taskId, Instant now) {
        if (!hasValidPricingPolicy()) return false;
        if (hasActivePublishedConfiguration(categoryId, taskId, now)) return false;
        return findActiveRate(categoryId, taskId, now).isPresent();
    }

    /**
     * True when a task supports instant direct booking via either:
     * (1) an active published Service Configuration with supports_instant=true, or
     * (2) valid authoritative category-rate fallback pricing when no active published config exists.
     * Never overrides an active published configuration that disallows instant booking.
     */
    public boolean isDirectBookingAvailable(long categoryId, long taskId, Instant now) {
        PublishedState published = publishedState(categoryId, taskId, now);
        if (published.present()) {
            return published.supportsInstant();
        }
        return hasValidPricingPolicy() && findActiveRate(categoryId, taskId, now).isPresent();
    }

    public Optional<ActiveRate> findActiveRate(long categoryId, long taskId, Instant now) {
        if (categoryId <= 0 || taskId <= 0) return Optional.empty();
        List<ActiveRate> rows = jdbc.query("""
                SELECT cr.id, cr.hourly_rate, cr.minimum_hours, cr.commission_percent, cr.effective_from
                FROM categories c
                JOIN tasks t ON t.category_id=c.id AND t.id=? AND t.active
                JOIN LATERAL (
                    SELECT id, hourly_rate, minimum_hours, commission_percent, effective_from
                    FROM category_rates
                    WHERE category_id=c.id
                      AND effective_from<=?::timestamptz
                      AND (effective_to IS NULL OR effective_to>?::timestamptz)
                    ORDER BY effective_from DESC
                    LIMIT 1
                ) cr ON true
                WHERE c.id=? AND c.active
                """, (rs, n) -> new ActiveRate(
                rs.getLong("id"),
                rs.getBigDecimal("hourly_rate"),
                rs.getBigDecimal("minimum_hours"),
                rs.getBigDecimal("commission_percent"),
                rs.getObject("effective_from")),
                taskId, now.toString(), now.toString(), categoryId);
        if (rows.isEmpty()) return Optional.empty();
        ActiveRate rate = rows.getFirst();
        if (!isValidRate(rate)) return Optional.empty();
        return Optional.of(rate);
    }

    /** Synthesizes the canonical HOURLY configuration definition for fallback pricing. */
    public Optional<ObjectNode> buildFallbackDefinition(long categoryId, long taskId, Instant now) {
        if (!supportsInstantFallback(categoryId, taskId, now)) return Optional.empty();
        return buildFallbackDefinitionFromRate(categoryId, taskId, now);
    }

    public Optional<ObjectNode> buildScheduledFallbackDefinition(long categoryId, long taskId, Instant now) {
        if (!supportsScheduledFallback(categoryId, taskId, now)) return Optional.empty();
        return buildFallbackDefinitionFromRate(categoryId, taskId, now);
    }

    private Optional<ObjectNode> buildFallbackDefinitionFromRate(long categoryId, long taskId, Instant now) {
        Optional<ActiveRate> rateOpt = findActiveRate(categoryId, taskId, now);
        if (rateOpt.isEmpty()) return Optional.empty();
        ActiveRate rate = rateOpt.get();
        String currency = payment.getGateway().getCurrency();
        BigDecimal min = rate.minimumHours().stripTrailingZeros();
        BigDecimal step = DEFAULT_STEP_HOURS;
        if (min.remainder(step).signum() != 0) {
            step = new BigDecimal("0.01");
        }
        BigDecimal max = min.compareTo(DEFAULT_MAX_HOURS) > 0 ? min : DEFAULT_MAX_HOURS;
        if (max.subtract(min).remainder(step).signum() != 0) {
            max = min.add(max.subtract(min).divide(step, 0, java.math.RoundingMode.FLOOR).multiply(step));
        }

        ObjectNode definition = json.createObjectNode();
        definition.put("currency", currency);
        ObjectNode duration = definition.putObject("duration");
        duration.put("minimum", min);
        duration.put("maximum", max);
        duration.put("step", step);
        duration.put("defaultValue", min);
        duration.put("unitLabel", "hours");
        definition.putArray("fields");
        return Optional.of(definition);
    }

    public boolean hasValidPricingPolicy() {
        if (!environment.getProperty("dynamic.booking.pricing-approved", Boolean.class, false)) {
            return false;
        }
        if (payment == null || payment.getGateway() == null || payment.getFee() == null) {
            return false;
        }
        String currency = payment.getGateway().getCurrency();
        if (currency == null || !currency.matches("[A-Z]{3}")) {
            return false;
        }
        BigDecimal fee = payment.getFee().getEstimatePercent();
        BigDecimal gst = payment.getFee().getGstPercentOnFee();
        return fee != null && fee.signum() >= 0 && fee.compareTo(new BigDecimal("100")) <= 0
                && gst != null && gst.signum() >= 0 && gst.compareTo(new BigDecimal("100")) <= 0;
    }

    private static boolean isValidRate(ActiveRate rate) {
        return rate.hourlyRate() != null && rate.hourlyRate().signum() > 0
                && rate.minimumHours() != null && rate.minimumHours().signum() > 0
                && rate.minimumHours().compareTo(DEFAULT_MAX_HOURS) <= 0
                && rate.commissionPercent() != null && rate.commissionPercent().signum() >= 0
                && rate.commissionPercent().compareTo(new BigDecimal("100")) <= 0;
    }
}
