ALTER TABLE scheduled_fulfilment_assignments
    ADD COLUMN readiness_assessment varchar(40),
    ADD COLUMN readiness_distance_meters double precision,
    ADD COLUMN route_eta_seconds double precision,
    ADD CONSTRAINT scheduled_readiness_distance_nonnegative
        CHECK (readiness_distance_meters IS NULL OR readiness_distance_meters >= 0),
    ADD CONSTRAINT scheduled_readiness_eta_nonnegative
        CHECK (route_eta_seconds IS NULL OR route_eta_seconds >= 0);
