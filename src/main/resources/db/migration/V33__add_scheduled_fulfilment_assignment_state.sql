CREATE TABLE scheduled_fulfilment_assignments (
    booking_id bigint NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    assignment_generation integer NOT NULL CHECK (assignment_generation >= 0),
    helper_id bigint NOT NULL REFERENCES helper_profiles(user_id),
    scheduled_at timestamptz NOT NULL,
    reminder_due_at timestamptz NOT NULL,
    reconfirmation_due_at timestamptz NOT NULL,
    reconfirmation_deadline_at timestamptz NOT NULL,
    readiness_due_at timestamptz NOT NULL,
    reconfirmation_status varchar(16) NOT NULL DEFAULT 'PENDING'
        CHECK (reconfirmation_status IN ('PENDING','CONFIRMED','UNAVAILABLE','MISSED')),
    reconfirmed_at timestamptz,
    readiness_status varchar(16) NOT NULL DEFAULT 'PENDING'
        CHECK (readiness_status IN ('PENDING','READY','UNAVAILABLE','FAILED')),
    readiness_checked_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (booking_id,assignment_generation),
    CHECK (reminder_due_at <= scheduled_at),
    CHECK (reconfirmation_due_at <= scheduled_at),
    CHECK (reconfirmation_deadline_at <= scheduled_at),
    CHECK (readiness_due_at <= scheduled_at),
    CHECK (reconfirmation_due_at <= reconfirmation_deadline_at),
    CHECK (reconfirmation_deadline_at <= readiness_due_at)
);
CREATE INDEX idx_scheduled_fulfilment_reconfirmation_due
    ON scheduled_fulfilment_assignments(reconfirmation_deadline_at,booking_id)
    WHERE reconfirmation_status='PENDING';
CREATE INDEX idx_scheduled_fulfilment_readiness_due
    ON scheduled_fulfilment_assignments(readiness_due_at,booking_id)
    WHERE readiness_status='PENDING';
