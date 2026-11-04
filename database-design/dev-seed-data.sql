-- DOSTH DEVELOPMENT SEED DATA
-- Fictional local test records only. Not production data.
-- Run once against an empty development database.

BEGIN;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM users) THEN
        RAISE EXCEPTION 'Seed stopped: users table is not empty. Do not run this script twice.';
    END IF;
END $$;

-- 1. Users
INSERT INTO users (id, phone, role, status) VALUES
(10001, '+910000000001', 'ADMIN', 'ACTIVE'),
(10002, '+910000000002', 'CUSTOMER', 'ACTIVE'),
(10003, '+910000000003', 'CUSTOMER', 'ACTIVE'),
(10004, '+910000000004', 'HELPER', 'ACTIVE'),
(10005, '+910000000005', 'HELPER', 'ACTIVE');

-- 2. Customer profiles
INSERT INTO customer_profiles (user_id, full_name) VALUES
(10002, 'Test Customer One'),
(10003, 'Test Customer Two');

-- 3. Helper profiles
INSERT INTO helper_profiles
(user_id, full_name, approval_status, rating_average, rating_count, acceptance_rate, approved_at)
VALUES
(10004, 'Test Helper One', 'APPROVED', 4.80, 1, 95.00, now()),
(10005, 'Test Helper Two', 'APPROVED', 4.50, 0, 90.00, now());

-- 4. Categories
INSERT INTO categories (id, name, description, active) VALUES
(20001, 'Home Cleaning', 'Fictional development category', true),
(20002, 'Appliance Repair', 'Fictional development category', true);

-- 5. Category rates
INSERT INTO category_rates
(category_id, hourly_rate, minimum_hours, commission_percent, effective_from)
VALUES
(20001, 250.00, 1.00, 10.00, now() - interval '1 day'),
(20002, 350.00, 1.00, 10.00, now() - interval '1 day');

-- 6. Tasks
INSERT INTO tasks (id, category_id, name, description, active) VALUES
(30001, 20001, 'Kitchen Cleaning', 'Sample kitchen cleaning task', true),
(30002, 20001, 'Bathroom Cleaning', 'Sample bathroom cleaning task', true),
(30003, 20002, 'Fan Repair', 'Sample fan repair task', true),
(30004, 20002, 'Washing Machine Check', 'Sample appliance inspection task', true);

-- 7. Helper-category mapping
INSERT INTO helper_categories (helper_id, category_id) VALUES
(10004, 20001),
(10005, 20002);

-- 8. Helper locations
INSERT INTO helper_locations (helper_id, location) VALUES
(10004, ST_SetSRID(ST_MakePoint(85.8245, 20.2961), 4326)::geography),
(10005, ST_SetSRID(ST_MakePoint(85.8310, 20.3010), 4326)::geography);

-- 9. KYC test records
INSERT INTO kyc_documents
(helper_id, document_type, object_key, status, reviewed_by, review_reason, reviewed_at)
VALUES
(10004, 'TEST_ID', 'dev-fixtures/helper-10004-test-id.pdf', 'APPROVED', 10001, 'Fictional development record', now()),
(10005, 'TEST_ID', 'dev-fixtures/helper-10005-test-id.pdf', 'APPROVED', 10001, 'Fictional development record', now());

-- 10. Dummy refresh-token hash
INSERT INTO refresh_tokens (user_id, token_hash, expires_at) VALUES
(10002, 'DEV_ONLY_NOT_A_REAL_TOKEN_HASH_10002', now() + interval '30 days');

-- 11. Bookings
INSERT INTO bookings
(id, customer_id, helper_id, category_id, booking_type, status,
 address_text, service_location, scheduled_at, estimated_hours,
 hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot,
 estimate_amount, assigned_at)
VALUES
(40001, 10002, 10004, 20001, 'SCHEDULED', 'PAID',
 'Fictional Test Address 1, Bhubaneswar',
 ST_SetSRID(ST_MakePoint(85.8200, 20.2900), 4326)::geography,
 now() - interval '2 days', 2.00, 250.00, 1.00, 10.00, 500.00, now() - interval '2 days'),
(40002, 10003, 10005, 20002, 'INSTANT', 'CANCELLED',
 'Fictional Test Address 2, Bhubaneswar',
 ST_SetSRID(ST_MakePoint(85.8350, 20.3050), 4326)::geography,
 NULL, 1.00, 350.00, 1.00, 10.00, 350.00, now() - interval '1 day');

-- 12. Booking items
INSERT INTO booking_items
(booking_id, task_id, quantity, estimated_hours, estimated_price_snapshot)
VALUES
(40001, 30001, 1, 1.00, 250.00),
(40001, 30002, 1, 1.00, 250.00),
(40002, 30003, 1, 1.00, 350.00);

-- 13. Booking events
INSERT INTO booking_events (booking_id, event_type, actor_user_id, payload) VALUES
(40001, 'BOOKING_CREATED', 10002, '{"source":"development-seed"}'::jsonb),
(40001, 'BOOKING_COMPLETED', 10004, '{"source":"development-seed"}'::jsonb),
(40001, 'PAYMENT_CONFIRMED', 10002, '{"source":"development-seed"}'::jsonb),
(40002, 'BOOKING_CANCELLED', 10003, '{"source":"development-seed"}'::jsonb);

-- 14. Job session
INSERT INTO job_sessions
(booking_id, start_otp_hash, otp_expires_at, otp_verified_at, started_at, ended_at)
VALUES
(40001, 'DEV_ONLY_DUMMY_OTP_HASH', now() - interval '2 days',
 now() - interval '2 days', now() - interval '2 days',
 now() - interval '2 days' + interval '2 hours');

-- 15. Billing record
INSERT INTO billing_records
(booking_id, actual_minutes, billable_minutes, hourly_rate_snapshot,
 minimum_hours_snapshot, subtotal_amount, commission_percent_snapshot,
 commission_amount, total_amount)
VALUES
(40001, 120, 120, 250.00, 1.00, 500.00, 10.00, 50.00, 500.00);

-- 16. Cancellation record
INSERT INTO cancellations (booking_id, cancelled_by, reason, fee_amount) VALUES
(40002, 10003, 'Fictional test cancellation', 0.00);

-- 17. Payment records
INSERT INTO payments
(booking_id, gateway, gateway_order_id, gateway_payment_id, amount, currency, status, paid_at)
VALUES
(40001, 'TEST_GATEWAY', 'DEV_ORDER_40001', 'DEV_PAYMENT_40001', 500.00, 'INR', 'SUCCESS', now() - interval '2 days'),
(40002, 'TEST_GATEWAY', 'DEV_ORDER_40002', 'DEV_PAYMENT_40002', 350.00, 'INR', 'FAILED', NULL);

-- 18. Rating
INSERT INTO ratings (booking_id, from_user_id, to_user_id, score, tags, comment) VALUES
(40001, 10002, 10004, 5, '["punctual", "professional"]'::jsonb, 'Fictional test review');

-- 19. Dispute
INSERT INTO disputes (booking_id, raised_by, status, reason, resolution, resolved_by, resolved_at) VALUES
(40001, 10002, 'RESOLVED', 'Fictional test dispute', 'Closed for development testing', 10001, now());

-- 20. Notifications
INSERT INTO notifications (user_id, booking_id, event_type, channel, status, sent_at) VALUES
(10002, 40001, 'BOOKING_COMPLETED', 'PUSH', 'DELIVERED', now()),
(10004, 40001, 'NEW_BOOKING', 'SMS', 'SENT', now()),
(10003, 40002, 'BOOKING_CANCELLED', 'EMAIL', 'DELIVERED', now());

-- 21. Audit logs
INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, metadata) VALUES
(10001, 'DEV_SEED_CREATED', 'users', 10001, '{"environment":"local-development"}'::jsonb),
(10002, 'BOOKING_CREATED', 'bookings', 40001, '{"source":"development-seed"}'::jsonb);

-- 22. Outbox event
INSERT INTO outbox (aggregate_type, aggregate_id, event_type, payload, status, published_at) VALUES
('BOOKING', 40001, 'BOOKING_COMPLETED', '{"source":"development-seed","bookingId":40001}'::jsonb, 'PUBLISHED', now());

-- Keep identity sequences ahead of the explicit IDs above.
SELECT setval(pg_get_serial_sequence('users', 'id'), (SELECT MAX(id) FROM users));
SELECT setval(pg_get_serial_sequence('categories', 'id'), (SELECT MAX(id) FROM categories));
SELECT setval(pg_get_serial_sequence('tasks', 'id'), (SELECT MAX(id) FROM tasks));
SELECT setval(pg_get_serial_sequence('bookings', 'id'), (SELECT MAX(id) FROM bookings));

COMMIT;
