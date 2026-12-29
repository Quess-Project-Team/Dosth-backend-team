ALTER TABLE dynamic_booking_quotes
    DROP CONSTRAINT chk_dynamic_booking_quotes_fallback_mode;

ALTER TABLE dynamic_booking_quotes
    ADD CONSTRAINT chk_dynamic_booking_quotes_fallback_mode
        CHECK (
            pricing_source <> 'CATEGORY_RATE_FALLBACK'
            OR (
                pricing_model = 'HOURLY'
                AND booking_mode IN ('INSTANT', 'SCHEDULED')
                AND (
                    booking_mode <> 'SCHEDULED'
                    OR upper(coalesce(context_snapshot->>'assignmentMode', 'AUTOMATIC')) IN ('AUTOMATIC', 'DIRECT')
                )
            )
        );
