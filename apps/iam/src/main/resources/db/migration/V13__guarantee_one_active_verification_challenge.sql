-- Redis counts starts now, so the database only has to keep one active challenge per email and
-- purpose. Older duplicates must go first, or the index cannot be built.
UPDATE iam_identity.email_verification_challenges older
SET invalidated_at = GREATEST(CURRENT_TIMESTAMP, older.created_at)
WHERE older.verified_at IS NULL
  AND older.invalidated_at IS NULL
  AND EXISTS (
      SELECT 1
      FROM iam_identity.email_verification_challenges newer
      WHERE newer.email_fingerprint = older.email_fingerprint
        AND newer.purpose = older.purpose
        AND newer.verified_at IS NULL
        AND newer.invalidated_at IS NULL
        AND (newer.created_at, newer.id) > (older.created_at, older.id)
  );

CREATE UNIQUE INDEX email_verification_challenges_active_uidx
    ON iam_identity.email_verification_challenges (email_fingerprint, purpose)
    WHERE verified_at IS NULL AND invalidated_at IS NULL;

-- These served only the counting queries. Cleanup still uses the other indexes.
DROP INDEX iam_identity.email_verification_challenges_email_created_idx;
DROP INDEX iam_identity.email_verification_challenges_created_idx;

-- Also drops its index and check.
ALTER TABLE iam_identity.email_verification_challenges
    DROP COLUMN requester_fingerprint;

DROP TABLE iam_identity.email_verification_operation_guards;
