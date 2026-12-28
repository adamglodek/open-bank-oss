// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

import { afterEach, describe, expect, it, vi } from 'vitest'
import { NextRequest } from 'next/server'

const { authMock } = vi.hoisted(() => ({ authMock: vi.fn() }))
vi.mock('@/auth', () => ({ auth: authMock }))

import { GET } from '@/app/api/onboarding/app-usage/route'

const get = (query: string) => GET(new NextRequest(`http://localhost/api/onboarding/app-usage?${query}`))
const signedIn = () => authMock.mockResolvedValue({ user: { accessToken: 'operator-token' } })

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('app usage BFF', () => {
  it('needs a signed-in operator and a real date range before it queries anything', async () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    authMock.mockResolvedValue(null)
    expect((await get('from=2026-12-01&to=2026-12-28')).status).toBe(401)
    signedIn()
    expect((await get("from=2026-12-01&to=2026-12-28') OR 1=1 --")).status).toBe(400)
    expect((await get('from=2026-12-01')).status).toBe(400)

    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('reads ClickHouse numbers sent as text and keeps a missing duration apart from zero', async () => {
    signedIn()
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init: { body: string }) => {
      const sql = init.body
      const data = sql.includes('uniqExact(session_id)') ? [{ installs: '7', sessions: '9' }]
        : sql.includes('gold_app_install_milestones') ? [{ opened: '5', offer_viewed: '4', kyc_started: '1' }]
          : sql.includes("AND offer != ''") ? [
            { offer: 'REWARDS_STORY', views: '6', installs: '4', tapped: '2', median_ms: 8240 },
            { offer: 'SAVINGS_CZK_STORY', views: '1', installs: '1', tapped: '0', median_ms: null },
          ] : []
      return new Response(JSON.stringify({ data }))
    }))

    const body = await (await get('from=2026-12-01&to=2026-12-28')).json()

    expect(body.activeInstalls).toBe(7)
    expect(body.milestones[0]).toEqual({ milestone: 'opened', installs: 5 })
    expect(body.milestones.at(-1)).toEqual({ milestone: 'kyc_completed', installs: 0 })
    expect(body.offers.map((o: { medianSeconds: number | null }) => o.medianSeconds)).toEqual([8.2, null])
  })

  it('answers 502 instead of zeros when ClickHouse fails', async () => {
    signedIn()
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('down')))
    vi.spyOn(console, 'error').mockImplementation(() => undefined)

    expect((await get('from=2026-12-01&to=2026-12-28')).status).toBe(502)
  })
})
