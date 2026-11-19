-- V10__add_admin_bookings_disputes_reports_indexes.sql
-- Add indexes for Admin Bookings search, filtering and sorting
CREATE INDEX IF NOT EXISTS idx_bookings_status_created_at ON bookings (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_bookings_created_at_desc ON bookings (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_bookings_category_id ON bookings (category_id);
CREATE INDEX IF NOT EXISTS idx_bookings_helper_id ON bookings (helper_id);

-- Add indexes for Admin Disputes queue, filters and lookup
CREATE INDEX IF NOT EXISTS idx_disputes_created_at_desc ON disputes (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_disputes_raised_by ON disputes (raised_by);

-- Add indexes for Admin Audit Logs queries and chronological pagination
CREATE INDEX IF NOT EXISTS idx_audit_logs_created_at_desc ON audit_logs (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_actor_created_desc ON audit_logs (actor_user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_action_created_desc ON audit_logs (action, created_at DESC);

-- Add index for Payment Reports and Reconciliation
CREATE INDEX IF NOT EXISTS idx_payments_status_paid_at ON payments (status, paid_at);
