-- Metadata only: OTP display copies remain encrypted and short-lived in Redis.
ALTER TABLE job_sessions
    ADD COLUMN otp_last_issued_at timestamptz,
    ADD COLUMN otp_issue_window_started_at timestamptz,
    ADD COLUMN otp_issue_count integer NOT NULL DEFAULT 0 CHECK (otp_issue_count >= 0);
