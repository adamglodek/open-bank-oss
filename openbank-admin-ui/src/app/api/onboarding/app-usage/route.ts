// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

// App usage board: reads the views from openbank-analytics-sink V19__app_events.sql. They hold only
// customers who agreed to analytics, by random installation id.

import { NextRequest, NextResponse } from 'next/server'
import { auth } from '@/auth'
import { clickhouseRows } from '@/lib/clickhouse/query'
import { APP_MILESTONES, type AppUsage } from '@/lib/onboarding/appUsage'

export const dynamic = 'force-dynamic'

const EVENTS = 'openbank_analytics.gold_app_events'
const MILESTONES = 'openbank_analytics.gold_app_install_milestones'
const NO_STORE = { 'Cache-Control': 'no-store' }

const num = (value: unknown) => Number(value ?? 0) || 0
const seconds = (value: unknown) => (value == null ? null : Math.round(Number(value) / 100) / 10)

/** Only a real YYYY-MM-DD is ever put into SQL. */
function isDay(value: string | null): value is string {
  return value !== null && /^\d{4}-\d{2}-\d{2}$/.test(value) && !Number.isNaN(Date.parse(`${value}T00:00:00Z`))
}

export async function GET(req: NextRequest) {
  const session = await auth()
  if (!session?.user?.accessToken) {
    return NextResponse.json({ error: 'Unauthorized' }, { status: 401 })
  }
  const from = req.nextUrl.searchParams.get('from')
  const to = req.nextUrl.searchParams.get('to')
  if (!isDay(from) || !isDay(to)) {
    return NextResponse.json({ error: 'from and to must be YYYY-MM-DD' }, { status: 400 })
  }
  const range = `BETWEEN toDate('${from}') AND toDate('${to}')`

  try {
    const [totals, milestones, screens, offers, taps] = await Promise.all([
      clickhouseRows(`
        SELECT uniqExact(install_id) AS installs, uniqExact(session_id) AS sessions
        FROM ${EVENTS} WHERE day ${range}`),
      clickhouseRows(`
        SELECT count() AS opened, ${APP_MILESTONES.slice(1).map(m => `sum(${m}) AS ${m}`).join(', ')}
        FROM ${MILESTONES} WHERE first_day ${range}`),
      clickhouseRows(`
        SELECT s.screen AS screen, s.views AS views, s.installs AS installs, s.median_ms AS median_ms, l.sessions AS last_seen
        FROM (
          SELECT screen, countIf(name = 'SCREEN_VIEWED') AS views,
                 uniqExactIf(install_id, name = 'SCREEN_VIEWED') AS installs,
                 if(countIf(name = 'SCREEN_LEFT') = 0, NULL,
                    quantileExactIf(0.5)(assumeNotNull(duration_ms), name = 'SCREEN_LEFT')) AS median_ms
          FROM ${EVENTS} WHERE day ${range} AND screen != '' GROUP BY screen HAVING views > 0
        ) AS s
        LEFT JOIN (
          SELECT screen, count() AS sessions FROM (
            SELECT session_id, argMax(screen, occurred_at) AS screen
            FROM ${EVENTS} WHERE day ${range} AND name = 'SCREEN_VIEWED' GROUP BY session_id
          ) GROUP BY screen
        ) AS l ON l.screen = s.screen
        ORDER BY views DESC, screen LIMIT 50`),
      clickhouseRows(`
        SELECT offer, countIf(name = 'OFFER_VIEWED') AS views,
               uniqExactIf(install_id, name = 'OFFER_VIEWED') AS installs,
               uniqExactIf(install_id, name = 'OFFER_TAPPED') AS tapped,
               if(countIf(name = 'OFFER_LEFT') = 0, NULL,
                  quantileExactIf(0.5)(assumeNotNull(duration_ms), name = 'OFFER_LEFT')) AS median_ms
        FROM ${EVENTS} WHERE day ${range} AND offer != ''
        GROUP BY offer ORDER BY views DESC, offer LIMIT 50`),
      clickhouseRows(`
        SELECT screen, element, count() AS taps, uniqExact(install_id) AS installs
        FROM ${EVENTS} WHERE day ${range} AND name = 'ELEMENT_TAPPED'
        GROUP BY screen, element ORDER BY taps DESC, screen, element LIMIT 30`),
    ])

    const body: AppUsage = {
      from,
      to,
      activeInstalls: num(totals[0]?.installs),
      sessions: num(totals[0]?.sessions),
      milestones: APP_MILESTONES.map(milestone => ({ milestone, installs: num(milestones[0]?.[milestone]) })),
      screens: screens.map(r => ({
        screen: String(r.screen), views: num(r.views), installs: num(r.installs),
        medianSeconds: seconds(r.median_ms), lastSeen: num(r.last_seen),
      })),
      offers: offers.map(r => ({
        offer: String(r.offer), views: num(r.views), installs: num(r.installs),
        tappedInstalls: num(r.tapped), medianSeconds: seconds(r.median_ms),
      })),
      taps: taps.map(r => ({
        screen: String(r.screen), element: String(r.element), taps: num(r.taps), installs: num(r.installs),
      })),
    }
    return NextResponse.json(body, { headers: NO_STORE })
  } catch (error) {
    console.error('app usage query failed:', error instanceof Error ? error.message : 'unknown error')
    return NextResponse.json({ error: 'App usage is unavailable' }, { status: 502, headers: NO_STORE })
  }
}
