CREATE TABLE user_credentials (
    user_id BIGINT PRIMARY KEY,
    username VARCHAR(30) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    password_changed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_user_credentials_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_user_credentials_username CHECK (username = lower(username) AND username ~ '^[a-z][a-z0-9_.]{3,29}$')
);

CREATE UNIQUE INDEX uq_user_credentials_username ON user_credentials (username);

ALTER TABLE customer_profiles ADD COLUMN email VARCHAR(254);

COMMENT ON TABLE user_credentials IS 'Stores credentials for username and password login for CUSTOMER and HELPER accounts; phone and OTP columns remain in users for a possible later phone+OTP login.';
