-- SPDX-License-Identifier: Apache-2.0
-- Copyright (c) OpenBank contributors.
-- Unfinished sign-ups. Separate from onboarding_records, which has one row per party: a draft exists
-- before any party does. A closed draft keeps only its id, so a late save cannot bring it back.
--
-- Rollback:
--   DROP TABLE onboarding_drafts;

CREATE TABLE onboarding_drafts (
    draft_id       UUID PRIMARY KEY,
    step           TEXT,
    notice_version TEXT,
    legal_name     TEXT,
    email          TEXT,
    created_at     TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL,
    closed_at      TIMESTAMPTZ,
    CONSTRAINT onboarding_drafts_open_or_erased CHECK (
        (closed_at IS NULL AND step IS NOT NULL AND notice_version IS NOT NULL)
        OR (closed_at IS NOT NULL AND step IS NULL AND notice_version IS NULL
            AND legal_name IS NULL AND email IS NULL)
    )
);

CREATE INDEX idx_onboarding_drafts_updated ON onboarding_drafts (updated_at DESC);
