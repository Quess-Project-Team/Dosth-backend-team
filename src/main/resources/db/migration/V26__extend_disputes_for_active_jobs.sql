-- Extend disputes to support in-progress reporting, categorization, booking-state snapshot, and update tracking.
-- Uses a non-unique index on (booking_id, raised_by, status) so any existing rows remain safe.

ALTER TABLE disputes
    ADD COLUMN category varchar(32) NOT NULL DEFAULT 'GENERAL',
    ADD COLUMN raised_at_booking_status booking_status NULL,
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();

ALTER TABLE disputes
    ADD CONSTRAINT chk_disputes_category
        CHECK (category IN ('GENERAL', 'SAFETY', 'BEHAVIOR', 'SERVICE_QUALITY', 'BILLING_OVERTIME', 'DAMAGE', 'OTHER'));

CREATE INDEX idx_disputes_booking_reporter_status
    ON disputes (booking_id, raised_by, status);
