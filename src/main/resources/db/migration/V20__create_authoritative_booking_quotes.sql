CREATE TABLE dynamic_booking_quotes (
 id uuid PRIMARY KEY,
 customer_id bigint NOT NULL REFERENCES users(id),
 configuration_id bigint NOT NULL,
 revision_id bigint NOT NULL,
 pricing_model varchar(20) NOT NULL CHECK (pricing_model IN ('HOURLY','FIXED','QUANTITY','PACKAGE')),
 booking_mode varchar(20) NOT NULL CHECK (booking_mode IN ('INSTANT','SCHEDULED')),
 context_snapshot jsonb NOT NULL CHECK (jsonb_typeof(context_snapshot)='object'),
 configuration_snapshot jsonb NOT NULL CHECK (jsonb_typeof(configuration_snapshot)='object'),
 rate_snapshot jsonb NOT NULL CHECK (jsonb_typeof(rate_snapshot)='object'),
 breakdown jsonb NOT NULL CHECK (jsonb_typeof(breakdown)='object'),
 created_at timestamptz NOT NULL,
 expires_at timestamptz NOT NULL CHECK (expires_at>created_at),
 state varchar(20) NOT NULL DEFAULT 'OPEN' CHECK (state IN ('OPEN','CONSUMED','INVALIDATED')),
 booking_id bigint UNIQUE REFERENCES bookings(id),
 FOREIGN KEY(configuration_id,revision_id) REFERENCES service_configuration_revisions(configuration_id,id),
 CHECK ((state='CONSUMED' AND booking_id IS NOT NULL) OR (state<>'CONSUMED' AND booking_id IS NULL)),
 CHECK (breakdown ?& ARRAY['currency','subtotalMinor','feeMinor','taxMinor','discountMinor','totalMinor','lineItems']),
 CHECK ((breakdown->>'currency') ~ '^[A-Z]{3}$'),
 CHECK (jsonb_typeof(breakdown->'subtotalMinor')='number' AND jsonb_typeof(breakdown->'feeMinor')='number' AND jsonb_typeof(breakdown->'taxMinor')='number' AND jsonb_typeof(breakdown->'discountMinor')='number' AND jsonb_typeof(breakdown->'totalMinor')='number'),
 CHECK (jsonb_typeof(breakdown->'lineItems')='array'),
 CHECK ((breakdown->>'subtotalMinor')::numeric>=0 AND (breakdown->>'feeMinor')::numeric>=0 AND (breakdown->>'taxMinor')::numeric>=0 AND (breakdown->>'discountMinor')::numeric>=0),
 CHECK ((breakdown->>'totalMinor')::numeric BETWEEN 0 AND 9007199254740991),
 CHECK ((breakdown->>'totalMinor')::numeric=(breakdown->>'subtotalMinor')::numeric+(breakdown->>'feeMinor')::numeric+(breakdown->>'taxMinor')::numeric-(breakdown->>'discountMinor')::numeric)
);
CREATE INDEX idx_dynamic_quotes_owner_expiry ON dynamic_booking_quotes(customer_id,expires_at);
CREATE FUNCTION protect_dynamic_quote_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='DELETE' OR OLD.state<>'OPEN' OR
 ROW(NEW.id,NEW.customer_id,NEW.configuration_id,NEW.revision_id,NEW.pricing_model,NEW.booking_mode,NEW.context_snapshot,NEW.configuration_snapshot,NEW.rate_snapshot,NEW.breakdown,NEW.created_at,NEW.expires_at)
 IS DISTINCT FROM ROW(OLD.id,OLD.customer_id,OLD.configuration_id,OLD.revision_id,OLD.pricing_model,OLD.booking_mode,OLD.context_snapshot,OLD.configuration_snapshot,OLD.rate_snapshot,OLD.breakdown,OLD.created_at,OLD.expires_at)
 THEN RAISE EXCEPTION 'QUOTE_SNAPSHOT_IMMUTABLE' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER immutable_dynamic_quote_snapshot BEFORE UPDATE OR DELETE ON dynamic_booking_quotes
 FOR EACH ROW EXECUTE FUNCTION protect_dynamic_quote_snapshot();
