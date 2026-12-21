-- Profile picture metadata for admin_credentials, customer_profiles, and helper_profiles.
-- Existing legacy photo_object_key values on customer_profiles and helper_profiles without
-- metadata remain valid at the schema level, are treated as absent on delivery (404), and are
-- overwritten on the next profile-picture upload or removal.

ALTER TABLE admin_credentials
    ADD COLUMN photo_object_key varchar(500),
    ADD COLUMN photo_media_type varchar(50),
    ADD COLUMN photo_size_bytes bigint,
    ADD COLUMN photo_sha256 char(64),
    ADD COLUMN photo_updated_at timestamptz,
    ADD CONSTRAINT ck_admin_photo_size CHECK (photo_size_bytes IS NULL OR photo_size_bytes > 0),
    ADD CONSTRAINT ck_admin_photo_sha CHECK (photo_sha256 IS NULL OR photo_sha256 ~ '^[0-9a-fA-F]{64}$'),
    ADD CONSTRAINT ck_admin_photo_type CHECK (photo_media_type IS NULL OR photo_media_type IN ('image/png', 'image/jpeg')),
    ADD CONSTRAINT ck_admin_photo_metadata CHECK (
        num_nonnulls(photo_object_key, photo_media_type, photo_size_bytes, photo_sha256, photo_updated_at) IN (0, 5)
    );

ALTER TABLE customer_profiles
    ADD COLUMN photo_media_type varchar(50),
    ADD COLUMN photo_size_bytes bigint,
    ADD COLUMN photo_sha256 char(64),
    ADD COLUMN photo_updated_at timestamptz,
    ADD CONSTRAINT ck_customer_photo_size CHECK (photo_size_bytes IS NULL OR photo_size_bytes > 0),
    ADD CONSTRAINT ck_customer_photo_sha CHECK (photo_sha256 IS NULL OR photo_sha256 ~ '^[0-9a-fA-F]{64}$'),
    ADD CONSTRAINT ck_customer_photo_type CHECK (photo_media_type IS NULL OR photo_media_type IN ('image/png', 'image/jpeg')),
    ADD CONSTRAINT ck_customer_photo_metadata CHECK (
        num_nonnulls(photo_media_type, photo_size_bytes, photo_sha256, photo_updated_at) IN (0, 4)
    ),
    ADD CONSTRAINT ck_customer_photo_key_required CHECK (
        photo_object_key IS NOT NULL OR photo_media_type IS NULL
    );

ALTER TABLE helper_profiles
    ADD COLUMN photo_media_type varchar(50),
    ADD COLUMN photo_size_bytes bigint,
    ADD COLUMN photo_sha256 char(64),
    ADD COLUMN photo_updated_at timestamptz,
    ADD CONSTRAINT ck_helper_photo_size CHECK (photo_size_bytes IS NULL OR photo_size_bytes > 0),
    ADD CONSTRAINT ck_helper_photo_sha CHECK (photo_sha256 IS NULL OR photo_sha256 ~ '^[0-9a-fA-F]{64}$'),
    ADD CONSTRAINT ck_helper_photo_type CHECK (photo_media_type IS NULL OR photo_media_type IN ('image/png', 'image/jpeg')),
    ADD CONSTRAINT ck_helper_photo_metadata CHECK (
        num_nonnulls(photo_media_type, photo_size_bytes, photo_sha256, photo_updated_at) IN (0, 4)
    ),
    ADD CONSTRAINT ck_helper_photo_key_required CHECK (
        photo_object_key IS NOT NULL OR photo_media_type IS NULL
    );
