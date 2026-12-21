-- Persist a customer's direct assignment intent independently from the accepted helper.
-- Existing rows keep the legacy automatic-dispatch behavior.
ALTER TABLE bookings
    ADD COLUMN assignment_mode varchar(12) NOT NULL DEFAULT 'AUTOMATIC',
    ADD COLUMN selected_helper_id bigint REFERENCES helper_profiles(user_id);

ALTER TABLE bookings
    ADD CONSTRAINT ck_bookings_assignment_mode
        CHECK (assignment_mode IN ('AUTOMATIC', 'DIRECT')),
    ADD CONSTRAINT ck_bookings_selected_helper_mode
        CHECK (
            (assignment_mode = 'AUTOMATIC' AND selected_helper_id IS NULL)
            OR (assignment_mode = 'DIRECT' AND selected_helper_id IS NOT NULL)
        );

-- Supports direct-request lookup and helper_profiles FK checks without indexing automatic rows.
CREATE INDEX idx_bookings_direct_selected_helper
    ON bookings (selected_helper_id)
    WHERE assignment_mode = 'DIRECT';
