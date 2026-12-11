-- Additive round progress; legacy attempts remain complete and retain their behavior.
ALTER TABLE helper_dispatch_attempts
    ADD COLUMN fanout_complete boolean NOT NULL DEFAULT true,
    ADD COLUMN fanout_cursor bigint NOT NULL DEFAULT 0 CHECK (fanout_cursor >= 0),
    ADD COLUMN fanout_upper_id bigint NOT NULL DEFAULT 0 CHECK (fanout_upper_id >= 0),
    ADD COLUMN notification_cursor bigint NOT NULL DEFAULT 0 CHECK (notification_cursor >= 0),
    ADD COLUMN notification_complete boolean NOT NULL DEFAULT true,
    ADD COLUMN fanout_updated_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN opened_at timestamptz;
CREATE INDEX idx_helper_fanout_recovery ON helper_dispatch_attempts(fanout_updated_at)
    WHERE status='OPEN' AND (NOT fanout_complete OR NOT notification_complete);
