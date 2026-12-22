-- One-time backfill of helper_profiles.acceptance_rate from authoritative helper_job_offers.
-- Formula: ROUND(100.0 * ACCEPTED / NULLIF(ACCEPTED + REJECTED + EXPIRED, 0), 2),
-- defaulting to 0.00 when a helper has no decided offers. WITHDRAWN and PENDING offers are ignored.
-- Note: idx_helper_offers_inbox on helper_job_offers(helper_id, status, expires_at, id) from V8
-- already covers (helper_id, status) lookups, so no duplicate index is added.

UPDATE helper_profiles hp
SET acceptance_rate = COALESCE(calc.rate, 0.00)
FROM (
    SELECT hp_inner.user_id,
           ROUND(
               100.0 * COUNT(*) FILTER (WHERE o.status = 'ACCEPTED')
               / NULLIF(COUNT(*) FILTER (WHERE o.status IN ('ACCEPTED', 'REJECTED', 'EXPIRED')), 0),
               2
           ) AS rate
    FROM helper_profiles hp_inner
    LEFT JOIN helper_job_offers o ON o.helper_id = hp_inner.user_id
    GROUP BY hp_inner.user_id
) calc
WHERE hp.user_id = calc.user_id
  AND hp.acceptance_rate IS DISTINCT FROM COALESCE(calc.rate, 0.00);
