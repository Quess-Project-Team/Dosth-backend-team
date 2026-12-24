-- Add a fifth KYC document type and persist the per-application rollout policy.
-- Existing applications are grandfathered; new applications inherit the runtime rollout flag.
ALTER TABLE helper_kyc_applications
    ADD COLUMN profile_photo_required boolean NOT NULL DEFAULT false;

ALTER TABLE kyc_documents
    DROP CONSTRAINT chk_current_kyc_metadata;

ALTER TABLE kyc_documents
    ADD CONSTRAINT chk_current_kyc_metadata CHECK (
        NOT is_current OR (
            revision > 0 AND media_type IN ('image/jpeg','image/png')
            AND original_filename IS NOT NULL AND size_bytes IS NOT NULL
            AND sha256 IS NOT NULL AND uploaded_at IS NOT NULL
            AND document_type IN (
                'GOVERNMENT_ID_FRONT','GOVERNMENT_ID_BACK','ADDRESS_PROOF','SELFIE_WITH_ID','PROFILE_PHOTO'
            )
            AND deleted_at IS NULL AND file_purged_at IS NULL
        )
    );
