CREATE TABLE admin_mfa_challenges (
    id BIGSERIAL PRIMARY KEY,

    admin_credential_id BIGINT NOT NULL,

    challenge_hash VARCHAR(64) NOT NULL UNIQUE,

    purpose VARCHAR(20) NOT NULL,

    expires_at TIMESTAMPTZ NOT NULL,

    consumed_at TIMESTAMPTZ,

    attempt_count INTEGER NOT NULL DEFAULT 0,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT fk_admin_mfa_challenges_credential
        FOREIGN KEY (admin_credential_id)
        REFERENCES admin_credentials(id)
        ON DELETE CASCADE,

    CONSTRAINT chk_admin_mfa_challenge_purpose
        CHECK (purpose IN ('LOGIN', 'ENROLLMENT')),

    CONSTRAINT chk_admin_mfa_challenge_attempts
        CHECK (attempt_count >= 0)
);

CREATE INDEX idx_admin_mfa_challenges_credential
    ON admin_mfa_challenges(admin_credential_id);

CREATE INDEX idx_admin_mfa_challenges_expiry
    ON admin_mfa_challenges(expires_at)
    WHERE consumed_at IS NULL;