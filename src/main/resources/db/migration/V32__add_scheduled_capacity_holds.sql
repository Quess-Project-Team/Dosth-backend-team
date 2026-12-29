CREATE TABLE scheduled_capacity_holds (
    booking_id bigint PRIMARY KEY REFERENCES bookings(id) ON DELETE CASCADE,
    category_id bigint NOT NULL REFERENCES categories(id),
    service_location geography(Point, 4326) NOT NULL,
    occupied_start timestamptz NOT NULL,
    occupied_end timestamptz NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('ACTIVE','CONVERTED','RELEASED')),
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (occupied_end > occupied_start),
    CHECK (expires_at > created_at)
);
CREATE INDEX idx_scheduled_capacity_holds_expiry ON scheduled_capacity_holds(expires_at) WHERE status='ACTIVE';
CREATE INDEX idx_scheduled_capacity_holds_interval ON scheduled_capacity_holds USING gist(tstzrange(occupied_start,occupied_end,'[)'));
