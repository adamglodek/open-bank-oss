-- SPDX-License-Identifier: Apache-2.0
-- Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
-- See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.
--
-- V19: app usage (opens, screens, taps, time on offers) from customers who agreed to analytics.
--
-- NOT bronze: bronze is kept for at least 10 years, and what somebody tapped must not be. Rows here
-- expire after 13 months, long enough to compare a month with the same month a year earlier.
--
-- install_id is a random number the app makes after the customer agreed and forgets when they switch
-- analytics off. No column can hold a customer id, an address or free text.
--
-- Safe to run twice.

CREATE TABLE IF NOT EXISTS openbank_analytics.silver_app_events
(
    -- Made by the app, so a batch that is sent again collapses onto the same row.
    event_id        UUID,
    install_id      UUID,
    session_id      UUID,
    occurred_at     DateTime64(3, 'UTC'),
    ingested_at     DateTime64(3, 'UTC'),
    name            LowCardinality(String),
    screen          LowCardinality(String),
    element         LowCardinality(String),
    offer           LowCardinality(String),
    duration_ms     Nullable(UInt32),
    platform        LowCardinality(String),
    app_version     LowCardinality(String),
    consent_version LowCardinality(String),
    synthetic       UInt8 DEFAULT 0
)
ENGINE = ReplacingMergeTree(ingested_at)
PARTITION BY toYYYYMM(occurred_at)
ORDER BY (toDate(occurred_at), install_id, event_id)
TTL toDateTime(occurred_at) + INTERVAL 13 MONTH;

-- What the reports read: duplicates collapsed, synthetic traffic left out.
CREATE OR REPLACE VIEW openbank_analytics.gold_app_events AS
SELECT
    toDate(occurred_at) AS day,
    install_id, session_id, occurred_at, name, screen, element, offer, duration_ms, platform, app_version
FROM openbank_analytics.silver_app_events FINAL
WHERE synthetic = 0;

-- How far each installation ever got, one row each, under the day it was first seen. Every flag
-- stands alone: somebody who starts onboarding without looking at an offer still counts there.
CREATE OR REPLACE VIEW openbank_analytics.gold_app_install_milestones AS
SELECT
    install_id,
    min(day)                                AS first_day,
    max(name = 'OFFER_VIEWED')              AS offer_viewed,
    max(name = 'OFFER_TAPPED')              AS offer_tapped,
    max(name = 'ONBOARDING_STARTED')        AS onboarding_started,
    max(name = 'ONBOARDING_COMPLETED')      AS onboarding_completed,
    max(name = 'KYC_STARTED')               AS kyc_started,
    max(name = 'KYC_COMPLETED')             AS kyc_completed
FROM openbank_analytics.gold_app_events
GROUP BY install_id;
