-- LedgerIQ initial schema
-- Conventions: money is NUMERIC(19,4); amounts are signed from the account's point of view:
--   negative = money leaving the account, positive = money arriving.
-- Calendar dates are DATE (America/Chicago); instants are TIMESTAMPTZ (UTC).

CREATE TABLE app_user (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email         TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One row per Plaid login (Item), file-import source or manual source.
CREATE TABLE institution (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id          BIGINT NOT NULL REFERENCES app_user(id),
    name             TEXT NOT NULL,
    source           TEXT NOT NULL CHECK (source IN ('PLAID','FILE_IMPORT','MANUAL')),
    plaid_item_id    TEXT UNIQUE,
    access_token_enc TEXT,
    sync_cursor      TEXT,
    status           TEXT NOT NULL DEFAULT 'OK' CHECK (status IN ('OK','LOGIN_REQUIRED','ERROR')),
    status_detail    TEXT,
    last_synced_at   TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE account (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id            BIGINT NOT NULL REFERENCES app_user(id),
    institution_id     BIGINT REFERENCES institution(id),
    plaid_account_id   TEXT UNIQUE,
    name               TEXT NOT NULL,
    display_name       TEXT,
    mask               TEXT,
    type               TEXT NOT NULL CHECK (type IN ('DEPOSITORY','CREDIT','LOAN','INVESTMENT','OTHER')),
    subtype            TEXT,
    source             TEXT NOT NULL DEFAULT 'PLAID' CHECK (source IN ('PLAID','FILE_IMPORT','MANUAL')),
    -- Balance as the institution reports it. For CREDIT and LOAN this is the amount owed (positive).
    current_balance    NUMERIC(19,4),
    available_balance  NUMERIC(19,4),
    credit_limit       NUMERIC(19,4),
    balance_as_of      TIMESTAMPTZ,
    freshness          TEXT NOT NULL DEFAULT 'LIVE' CHECK (freshness IN ('LIVE','ESTIMATED','CONFIRMED')),
    -- Manual / file-import accounts: balance = opening_balance + sum(transactions after opening_date)
    opening_balance    NUMERIC(19,4),
    opening_date       DATE,
    -- Transactions in OTHER accounts whose description matches this pattern are mirrored here (e.g. Apple Savings).
    mirror_pattern     TEXT,
    is_hidden          BOOLEAN NOT NULL DEFAULT false,
    last_activity_date DATE,
    archived_at        TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX account_user_idx ON account(user_id);

CREATE TABLE balance_snapshot (
    account_id    BIGINT NOT NULL REFERENCES account(id),
    snapshot_date DATE NOT NULL,
    balance       NUMERIC(19,4) NOT NULL,
    credit_limit  NUMERIC(19,4),
    PRIMARY KEY (account_id, snapshot_date)
);

CREATE TABLE credit_card_detail (
    account_id        BIGINT PRIMARY KEY REFERENCES account(id),
    apr               NUMERIC(7,4),
    promo_apr         NUMERIC(7,4),
    promo_end_date    DATE,
    statement_balance NUMERIC(19,4),
    statement_date    DATE,
    due_date          DATE,
    minimum_payment   NUMERIC(19,4),
    autopay_enabled   BOOLEAN,
    source            TEXT NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('PLAID','MANUAL'))
);

CREATE TABLE sync_log (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    institution_id BIGINT NOT NULL REFERENCES institution(id),
    started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ,
    added          INT NOT NULL DEFAULT 0,
    modified       INT NOT NULL DEFAULT 0,
    removed        INT NOT NULL DEFAULT 0,
    error          TEXT
);

CREATE TABLE import_batch (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id     BIGINT NOT NULL REFERENCES account(id),
    file_name      TEXT,
    format         TEXT NOT NULL DEFAULT 'CSV',
    imported_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    rows_total     INT NOT NULL DEFAULT 0,
    rows_new       INT NOT NULL DEFAULT 0,
    rows_duplicate INT NOT NULL DEFAULT 0,
    mirrors_replaced INT NOT NULL DEFAULT 0
);

-- Personal API tokens (used by the iOS Shortcut that uploads Wallet exports). Only a SHA-256 hash is stored.
CREATE TABLE api_token (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id      BIGINT NOT NULL REFERENCES app_user(id),
    name         TEXT NOT NULL,
    token_hash   TEXT NOT NULL UNIQUE,
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- budget

-- An account that receives paychecks, with its own "Ready to Assign".
CREATE TABLE main_envelope (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES app_user(id),
    account_id  BIGINT NOT NULL REFERENCES account(id),
    name        TEXT NOT NULL,
    sort_order  INT NOT NULL DEFAULT 0,
    archived_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX main_envelope_account_active ON main_envelope(account_id) WHERE archived_at IS NULL;

CREATE TABLE envelope (
    id                     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    main_envelope_id       BIGINT NOT NULL REFERENCES main_envelope(id),
    name                   TEXT NOT NULL,
    type                   TEXT NOT NULL CHECK (type IN ('BILL','SPENDING','OUTBOUND','CARD_PAYMENT','LOAN_PAYMENT')),
    destination_account_id BIGINT REFERENCES account(id),
    linked_card_account_id BIGINT REFERENCES account(id),
    target_type            TEXT NOT NULL DEFAULT 'NONE' CHECK (target_type IN ('NONE','MONTHLY','PER_PAYCHECK','BY_DATE')),
    target_amount          NUMERIC(19,4),
    target_date            DATE,
    sort_order             INT NOT NULL DEFAULT 0,
    archived_at            TIMESTAMPTZ
);
CREATE INDEX envelope_main_idx ON envelope(main_envelope_id);
CREATE UNIQUE INDEX envelope_card_active ON envelope(linked_card_account_id)
    WHERE linked_card_account_id IS NOT NULL AND archived_at IS NULL;

CREATE TABLE paycheck (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id           BIGINT NOT NULL REFERENCES app_user(id),
    deposit_date      DATE NOT NULL,
    official_pay_date DATE,
    net_total         NUMERIC(19,4) NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, deposit_date)
);

CREATE TABLE transfer_group (
    id     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    type   TEXT NOT NULL CHECK (type IN ('INTERNAL','CARD_PAYMENT','LOAN_PAYMENT','OUTBOUND','MIRROR')),
    status TEXT NOT NULL DEFAULT 'MATCHED' CHECK (status IN ('MATCHED','UNMATCHED'))
);

CREATE TABLE txn (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id            BIGINT NOT NULL REFERENCES app_user(id),
    account_id         BIGINT NOT NULL REFERENCES account(id),
    external_id        TEXT NOT NULL,
    source             TEXT NOT NULL CHECK (source IN ('PLAID','FILE_IMPORT','MANUAL','MIRROR')),
    import_batch_id    BIGINT REFERENCES import_batch(id),
    posted_date        DATE NOT NULL,
    authorized_date    DATE,
    amount             NUMERIC(19,4) NOT NULL,
    merchant_name      TEXT,
    raw_description    TEXT NOT NULL DEFAULT '',
    plaid_category     TEXT,
    pending            BOOLEAN NOT NULL DEFAULT false,
    transfer_group_id  BIGINT REFERENCES transfer_group(id),
    mirrored_from_id   BIGINT REFERENCES txn(id) ON DELETE CASCADE,
    paycheck_id        BIGINT REFERENCES paycheck(id),
    notes              TEXT,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (account_id, external_id)
);
CREATE INDEX txn_account_date_idx ON txn(account_id, posted_date DESC);
CREATE INDEX txn_user_date_idx ON txn(user_id, posted_date DESC);

-- The envelope ledger. An envelope's balance is SUM(amount). Nothing else stores it.
--   ASSIGN       money given to the envelope from Ready to Assign (+) or taken back (-)
--   MOVE         money moved between envelopes (one row each side, linked by related_envelope_id)
--   SPEND        a transaction (or part of one) allocated to the envelope; signed like the transaction
--   CARD_SHIFT   a credit card purchase moves money from the spending envelope into the card's payment envelope
--   ADJUST       manual correction
CREATE TABLE envelope_entry (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    envelope_id         BIGINT NOT NULL REFERENCES envelope(id),
    entry_type          TEXT NOT NULL CHECK (entry_type IN ('ASSIGN','MOVE','SPEND','CARD_SHIFT','ADJUST')),
    amount              NUMERIC(19,4) NOT NULL,
    related_envelope_id BIGINT REFERENCES envelope(id),
    txn_id              BIGINT REFERENCES txn(id) ON DELETE CASCADE,
    paycheck_id         BIGINT REFERENCES paycheck(id),
    note                TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX envelope_entry_env_idx ON envelope_entry(envelope_id);
CREATE INDEX envelope_entry_txn_idx ON envelope_entry(txn_id);

CREATE VIEW envelope_balance AS
SELECT e.id AS envelope_id, e.main_envelope_id, COALESCE(SUM(ee.amount), 0) AS balance
FROM envelope e
LEFT JOIN envelope_entry ee ON ee.envelope_id = e.id
GROUP BY e.id, e.main_envelope_id;

CREATE TABLE categorization_rule (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id          BIGINT NOT NULL REFERENCES app_user(id),
    priority         INT NOT NULL DEFAULT 100,
    pattern          TEXT NOT NULL,          -- case-insensitive "contains" match on merchant + description
    account_id       BIGINT REFERENCES account(id),
    amount_min       NUMERIC(19,4),
    amount_max       NUMERIC(19,4),
    envelope_id      BIGINT REFERENCES envelope(id),
    mark_as_transfer BOOLEAN NOT NULL DEFAULT false,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- debt

CREATE TABLE student_loan (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id          BIGINT NOT NULL REFERENCES app_user(id),
    servicer         TEXT NOT NULL,
    group_code       TEXT NOT NULL,
    loan_type        TEXT NOT NULL,
    regulatory_rate  NUMERIC(9,6) NOT NULL,
    effective_rate   NUMERIC(9,6) NOT NULL,
    principal        NUMERIC(19,4) NOT NULL,
    unpaid_interest  NUMERIC(19,4) NOT NULL DEFAULT 0,
    monthly_payment  NUMERIC(19,4) NOT NULL,
    due_day          INT NOT NULL CHECK (due_day BETWEEN 1 AND 31),
    accrued_through  DATE NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, servicer, group_code)
);

CREATE TABLE loan_entry (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    loan_id    BIGINT NOT NULL REFERENCES student_loan(id),
    entry_date DATE NOT NULL,
    type       TEXT NOT NULL CHECK (type IN ('INTEREST_ACCRUAL','PAYMENT_INTEREST','PAYMENT_PRINCIPAL','ADJUSTMENT')),
    amount     NUMERIC(19,4) NOT NULL,
    txn_id     BIGINT REFERENCES txn(id),
    note       TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX loan_entry_one_accrual_per_day ON loan_entry(loan_id, entry_date) WHERE type = 'INTEREST_ACCRUAL';
CREATE UNIQUE INDEX loan_entry_payment_once ON loan_entry(loan_id, txn_id, type) WHERE txn_id IS NOT NULL;

-- ---------------------------------------------------------------- planning

CREATE TABLE recurring_series (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id            BIGINT NOT NULL REFERENCES app_user(id),
    account_id         BIGINT NOT NULL REFERENCES account(id),
    merchant_key       TEXT NOT NULL,
    display_name       TEXT NOT NULL,
    expected_amount    NUMERIC(19,4) NOT NULL,
    frequency          TEXT NOT NULL CHECK (frequency IN ('WEEKLY','BIWEEKLY','MONTHLY')),
    last_seen_date     DATE NOT NULL,
    next_expected_date DATE NOT NULL,
    is_income          BOOLEAN NOT NULL DEFAULT false,
    envelope_id        BIGINT REFERENCES envelope(id),
    status             TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','MISSED','IGNORED')),
    UNIQUE (account_id, merchant_key)
);

CREATE TABLE goal (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id       BIGINT NOT NULL REFERENCES app_user(id),
    name          TEXT NOT NULL,
    target_amount NUMERIC(19,4) NOT NULL,
    target_date   DATE,
    account_id    BIGINT REFERENCES account(id),
    allocated     NUMERIC(19,4) NOT NULL DEFAULT 0,
    archived_at   TIMESTAMPTZ
);

CREATE TABLE alert (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES app_user(id),
    type        TEXT NOT NULL,
    severity    TEXT NOT NULL DEFAULT 'INFO' CHECK (severity IN ('INFO','WARN','CRITICAL')),
    message     TEXT NOT NULL,
    dedupe_key  TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    read_at     TIMESTAMPTZ,
    resolved_at TIMESTAMPTZ,
    UNIQUE (user_id, dedupe_key)
);

CREATE TABLE app_setting (
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    key     TEXT NOT NULL,
    value   TEXT NOT NULL,
    PRIMARY KEY (user_id, key)
);
