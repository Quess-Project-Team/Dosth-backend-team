DO $$
DECLARE
    dup_count integer;
BEGIN
    SELECT COUNT(*)
    INTO dup_count
    FROM (
        SELECT lower(trim(email))
        FROM customer_profiles
        WHERE email IS NOT NULL AND trim(email) <> ''
        GROUP BY lower(trim(email))
        HAVING COUNT(*) > 1
    ) duplicates;

    IF dup_count > 0 THEN
        RAISE EXCEPTION 'Cannot create unique email index uq_customer_profiles_email_lower: % duplicate email group(s) found in customer_profiles', dup_count;
    END IF;
END $$;

CREATE UNIQUE INDEX uq_customer_profiles_email_lower
    ON customer_profiles (lower(email))
    WHERE email IS NOT NULL AND email <> '';
