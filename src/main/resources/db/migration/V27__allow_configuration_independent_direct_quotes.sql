ALTER TABLE dynamic_booking_quotes
    ADD COLUMN pricing_source varchar(30) NOT NULL DEFAULT 'SERVICE_CONFIGURATION';

ALTER TABLE dynamic_booking_quotes
    ALTER COLUMN configuration_id DROP NOT NULL,
    ALTER COLUMN revision_id DROP NOT NULL;

ALTER TABLE dynamic_booking_quotes
    ADD CONSTRAINT chk_dynamic_booking_quotes_pricing_source
        CHECK (pricing_source IN ('SERVICE_CONFIGURATION', 'CATEGORY_RATE_FALLBACK')),
    ADD CONSTRAINT chk_dynamic_booking_quotes_config_nullability
        CHECK (
            (pricing_source = 'SERVICE_CONFIGURATION' AND configuration_id IS NOT NULL AND revision_id IS NOT NULL)
            OR (pricing_source = 'CATEGORY_RATE_FALLBACK' AND configuration_id IS NULL AND revision_id IS NULL)
        ),
    ADD CONSTRAINT chk_dynamic_booking_quotes_fallback_mode
        CHECK (
            pricing_source <> 'CATEGORY_RATE_FALLBACK'
            OR (pricing_model = 'HOURLY' AND booking_mode = 'INSTANT')
        );

CREATE OR REPLACE FUNCTION protect_dynamic_quote_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='DELETE' OR OLD.state<>'OPEN' OR
 ROW(NEW.id,NEW.customer_id,NEW.configuration_id,NEW.revision_id,NEW.pricing_source,NEW.pricing_model,NEW.booking_mode,NEW.context_snapshot,NEW.configuration_snapshot,NEW.rate_snapshot,NEW.breakdown,NEW.created_at,NEW.expires_at)
 IS DISTINCT FROM ROW(OLD.id,OLD.customer_id,OLD.configuration_id,OLD.revision_id,OLD.pricing_source,OLD.pricing_model,OLD.booking_mode,OLD.context_snapshot,OLD.configuration_snapshot,OLD.rate_snapshot,OLD.breakdown,OLD.created_at,OLD.expires_at)
 THEN RAISE EXCEPTION 'QUOTE_SNAPSHOT_IMMUTABLE' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
