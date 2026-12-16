-- V17 belongs exclusively to Kuna. Do not deploy this migration before his V17.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM flyway_schema_history WHERE version = '17' AND success) THEN
        RAISE EXCEPTION 'CATALOG_V17_PREREQUISITE_REQUIRED: apply and verify Kunas V17 before V18';
    END IF;
END $$;

ALTER TABLE categories
    ADD COLUMN image_object_key varchar(500),
    ADD COLUMN image_media_type varchar(50),
    ADD COLUMN image_size_bytes bigint,
    ADD COLUMN image_sha256 char(64),
    ADD COLUMN display_order integer NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_categories_display_order CHECK (display_order >= 0),
    ADD CONSTRAINT ck_categories_image_size CHECK (image_size_bytes IS NULL OR image_size_bytes > 0),
    ADD CONSTRAINT ck_categories_image_sha CHECK (image_sha256 IS NULL OR image_sha256 ~ '^[0-9a-fA-F]{64}$'),
    ADD CONSTRAINT ck_categories_image_metadata CHECK (num_nonnulls(image_object_key,image_media_type,image_size_bytes,image_sha256) IN (0,4)),
    ADD CONSTRAINT ck_categories_image_type CHECK (image_media_type IS NULL OR image_media_type IN ('image/png','image/jpeg'));

ALTER TABLE tasks
    ADD COLUMN image_object_key varchar(500),
    ADD COLUMN image_media_type varchar(50),
    ADD COLUMN image_size_bytes bigint,
    ADD COLUMN image_sha256 char(64),
    ADD COLUMN display_order integer NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_tasks_display_order CHECK (display_order >= 0),
    ADD CONSTRAINT ck_tasks_image_size CHECK (image_size_bytes IS NULL OR image_size_bytes > 0),
    ADD CONSTRAINT ck_tasks_image_sha CHECK (image_sha256 IS NULL OR image_sha256 ~ '^[0-9a-fA-F]{64}$'),
    ADD CONSTRAINT ck_tasks_image_metadata CHECK (num_nonnulls(image_object_key,image_media_type,image_size_bytes,image_sha256) IN (0,4)),
    ADD CONSTRAINT ck_tasks_image_type CHECK (image_media_type IS NULL OR image_media_type IN ('image/png','image/jpeg'));

CREATE INDEX idx_categories_display_order ON categories(display_order,id);
CREATE INDEX idx_tasks_category_display_order ON tasks(category_id,display_order,id);
