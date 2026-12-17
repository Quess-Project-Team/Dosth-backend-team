CREATE TABLE dynamic_booking_confirmations (
 customer_id bigint NOT NULL REFERENCES users(id),
 idempotency_key varchar(200) NOT NULL CHECK (length(btrim(idempotency_key))>0),
 quote_id uuid NOT NULL UNIQUE REFERENCES dynamic_booking_quotes(id),
 booking_id bigint NOT NULL UNIQUE REFERENCES bookings(id),
 response_snapshot jsonb NOT NULL CHECK (jsonb_typeof(response_snapshot)='object'),
 financial_snapshot jsonb NOT NULL CHECK (jsonb_typeof(financial_snapshot)='object'),
 created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(customer_id,idempotency_key)
);
CREATE FUNCTION protect_booking_confirmation_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'CONFIRMATION_SNAPSHOT_IMMUTABLE' USING ERRCODE='23514'; END $$;
CREATE TRIGGER immutable_booking_confirmation_snapshot BEFORE UPDATE OR DELETE ON dynamic_booking_confirmations
 FOR EACH ROW EXECUTE FUNCTION protect_booking_confirmation_snapshot();
