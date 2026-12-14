-- Add forced password change, session token versioning, and soft-delete fields
ALTER TABLE admin_credentials
    ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN password_changed_at TIMESTAMPTZ NULL,
    ADD COLUMN token_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN created_by BIGINT NULL REFERENCES users(id),
    ADD COLUMN deleted_at TIMESTAMPTZ NULL,
    ADD COLUMN deleted_by BIGINT NULL REFERENCES users(id);

-- Replace global unique constraint on username (V2) with partial unique index for active rows
ALTER TABLE admin_credentials
    DROP CONSTRAINT admin_credentials_username_key;

CREATE UNIQUE INDEX uq_admin_credentials_active_username
    ON admin_credentials (username)
    WHERE deleted_at IS NULL;
