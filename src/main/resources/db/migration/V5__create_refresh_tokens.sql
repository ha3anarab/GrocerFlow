-- GrocerFlow Phase 1 (P1-D8, ADR-008): Refresh tokens with family tracking for rotation and reuse detection.
-- Module ownership (ADR-003): owned exclusively by the identity module (intra-module FK to users).

CREATE TABLE refresh_tokens (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_id       UUID         NOT NULL,
    token_hash      VARCHAR(64)  NOT NULL UNIQUE,
    expires_at      TIMESTAMPTZ  NOT NULL,
    revoked_at      TIMESTAMPTZ  NULL,
    replaced_by_id  BIGINT       NULL REFERENCES refresh_tokens(id) ON DELETE SET NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_refresh_tokens_token_hash_sha256 CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_refresh_tokens_expires_after_created CHECK (expires_at > created_at),
    CONSTRAINT chk_refresh_tokens_replaced_requires_revoked CHECK (replaced_by_id IS NULL OR revoked_at IS NOT NULL),
    CONSTRAINT chk_refresh_tokens_not_self_replaced CHECK (replaced_by_id IS NULL OR replaced_by_id <> id)
);

CREATE INDEX idx_refresh_tokens_user_id    ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_family_id  ON refresh_tokens (family_id);
CREATE INDEX idx_refresh_tokens_expires_at ON refresh_tokens (expires_at);
CREATE UNIQUE INDEX uq_refresh_tokens_replaced_by_id
    ON refresh_tokens (replaced_by_id)
    WHERE replaced_by_id IS NOT NULL;
