-- Two-factor sign-in (TOTP) and one-time recovery codes.
ALTER TABLE app_user
    ADD COLUMN totp_secret_enc TEXT,
    ADD COLUMN totp_enabled    BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN totp_last_step  BIGINT;

CREATE TABLE recovery_code (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id   BIGINT NOT NULL REFERENCES app_user(id),
    code_hash TEXT NOT NULL UNIQUE,
    used_at   TIMESTAMPTZ
);

-- Goals are virtual slices of one account (e.g. Apple Savings): allocated amounts can't exceed its balance.
ALTER TABLE goal
    ADD COLUMN sort_order INT NOT NULL DEFAULT 0,
    ADD COLUMN created_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE goal ADD CONSTRAINT goal_allocated_nonnegative CHECK (allocated >= 0);
