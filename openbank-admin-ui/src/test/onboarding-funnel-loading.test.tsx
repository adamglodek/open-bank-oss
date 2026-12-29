// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import OnboardingPage from '@/app/onboarding/page'
import { LanguageProvider } from '@/lib/i18n/LanguageContext'
import { parseOnboardingDraftPage } from '@/lib/onboarding/drafts'

vi.mock('next-auth/react', () => ({
  useSession: () => ({ data: { user: { roles: ['ROLE_OPERATOR'] } }, status: 'authenticated' }),
  signIn: vi.fn(),
}))

const FUNNEL = { REGISTERED: 12, KYC_OPEN: 4, KYC_DOCUMENTS_REQUIRED: 2, KYC_UNDER_REVIEW: 1, SCA_PENDING: 3, ACTIVE: 40, BLOCKED: 1 }
const RECORDS = { items: [], total: 0, page: 0, size: 20 }
const DRAFTS = { items: [], total: 0, page: 0, size: 10 }
const record = (partyId: string, legalName: string, funnelStage: string) => ({
  partyId, legalName, email: null, partyStatus: 'PENDING_KYC', kycCaseId: null, kycStatus: 'OPEN',
  scaEnrolled: false, deviceCount: 0, funnelStage, blockedReason: null,
  createdAt: '2026-09-09T10:00:00Z', updatedAt: '2026-09-09T10:01:00Z',
})

const draft = (fields: object) => ({
  step: 'EMAIL', stepNumber: 3, stepCount: 5, legalName: null, email: null,
  createdAt: '2026-09-09T10:00:00Z', updatedAt: '2026-09-09T10:01:00Z', ...fields,
})

function response(status: number, body: unknown) {
  return new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } })
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { promise, resolve }
}

function renderPage() {
  return render(<LanguageProvider initialLanguage="en"><OnboardingPage /></LanguageProvider>)
}

function routedFetch(handlers: {
  funnel: () => Promise<Response>
  records: () => Promise<Response>
  drafts?: () => Promise<Response>
}) {
  return vi.fn((input: RequestInfo | URL) => {
    const url = String(input)
    if (url.includes('/onboarding/funnel')) return handlers.funnel()
    if (url.includes('/onboarding/records')) return handlers.records()
    if (url.includes('/onboarding/drafts')) return handlers.drafts?.() ?? Promise.resolve(response(200, DRAFTS))
    throw new Error(`unexpected fetch: ${url}`)
  })
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('onboarding funnel loading (issue #8233)', () => {
  it('never renders a fabricated 0 for the funnel tiles while the request is in flight', async () => {
    const funnelDeferred = deferred<Response>()
    vi.stubGlobal('fetch', routedFetch({
      funnel: () => funnelDeferred.promise,
      records: () => Promise.resolve(response(200, RECORDS)),
    }))

    renderPage()

    // Explicit, accessible loading announcement — not a silent zero.
    expect(await screen.findByRole('status', { name: 'Loading funnel counts…' })).toBeInTheDocument()
    expect(screen.queryByText('0')).not.toBeInTheDocument()

    await act(async () => {
      funnelDeferred.resolve(response(200, FUNNEL))
      await funnelDeferred.promise
    })

    expect(await screen.findByText('12')).toBeVisible()
    expect(screen.queryByRole('status', { name: 'Loading funnel counts…' })).not.toBeInTheDocument()
  })

  it('keeps stage tiles unclickable-as-zero and shows real counts once the funnel resolves', async () => {
    vi.stubGlobal('fetch', routedFetch({
      funnel: () => Promise.resolve(response(200, FUNNEL)),
      records: () => Promise.resolve(response(200, RECORDS)),
    }))

    renderPage()

    const group = await screen.findByRole('group', { name: 'Onboarding stage filters' })
    expect(within(group).getByText('12')).toBeVisible()
    expect(within(group).getByText('40')).toBeVisible()
    fireEvent.click(within(group).getByRole('button', { name: /Registered/ }))
    expect(within(group).getByRole('button', { name: /Registered/ })).toHaveAttribute('aria-pressed', 'true')
  })

  it('keeps Refresh busy until BOTH the records and the funnel requests resolve', async () => {
    const funnelDeferred = deferred<Response>()
    const recordsDeferred = deferred<Response>()
    vi.stubGlobal('fetch', routedFetch({
      funnel: () => Promise.resolve(response(200, FUNNEL)),
      records: () => Promise.resolve(response(200, RECORDS)),
    }))

    renderPage()
    await screen.findByText('12')
    await waitFor(() => expect(screen.getByRole('button', { name: 'Refresh onboarding' })).not.toBeDisabled())

    // Re-arm fetch: funnel resolves quickly, records stays pending.
    vi.stubGlobal('fetch', routedFetch({
      funnel: () => funnelDeferred.promise,
      records: () => recordsDeferred.promise,
    }))
    fireEvent.click(screen.getByRole('button', { name: 'Refresh onboarding' }))

    expect(screen.getByRole('button', { name: 'Refresh onboarding' })).toBeDisabled()

    await act(async () => {
      funnelDeferred.resolve(response(200, FUNNEL))
      await funnelDeferred.promise
    })
    // Funnel alone resolved — records is still pending, so Refresh must stay busy.
    expect(screen.getByRole('button', { name: 'Refresh onboarding' })).toBeDisabled()

    await act(async () => {
      recordsDeferred.resolve(response(200, RECORDS))
      await recordsDeferred.promise
    })

    await waitFor(() => expect(screen.getByRole('button', { name: 'Refresh onboarding' })).not.toBeDisabled())
  })

  it('does not fabricate a zero when the funnel request fails', async () => {
    vi.stubGlobal('fetch', routedFetch({
      funnel: () => Promise.reject(new Error('network down')),
      records: () => Promise.resolve(response(200, RECORDS)),
    }))

    renderPage()

    expect(await screen.findByText(/onboarding-service/i)).toBeVisible()
    expect(screen.queryByRole('group', { name: 'Onboarding stage filters' })).not.toBeInTheDocument()
    expect(screen.queryByText('0')).not.toBeInTheDocument()
  })

  it('never lets an older list response replace the active stage result', async () => {
    const oldRequest = deferred<Response>()
    const activeRequest = deferred<Response>()
    let recordsCalls = 0
    vi.stubGlobal('fetch', vi.fn((input: RequestInfo | URL) => {
      const url = String(input)
      if (url.includes('/onboarding/funnel')) return Promise.resolve(response(200, FUNNEL))
      if (url.includes('/onboarding/records')) return ++recordsCalls === 1 ? oldRequest.promise : activeRequest.promise
      if (url.includes('/onboarding/drafts')) return Promise.resolve(response(200, DRAFTS))
      throw new Error(`unexpected fetch: ${url}`)
    }))

    renderPage()
    const filters = await screen.findByRole('group', { name: 'Onboarding stage filters' })
    fireEvent.click(within(filters).getByRole('button', { name: /KYC Open/ }))

    await act(async () => {
      activeRequest.resolve(response(200, {
        items: [record('11111111-1111-4111-8111-111111111111', 'Current customer', 'KYC_OPEN')],
        total: 1, page: 0, size: 20, stageFilter: 'KYC_OPEN',
      }))
      await activeRequest.promise
    })
    expect(await screen.findByText('Current customer')).toBeVisible()

    await act(async () => {
      oldRequest.resolve(response(200, {
        items: [record('22222222-2222-4222-8222-222222222222', 'Stale customer', 'ACTIVE')],
        total: 1, page: 0, size: 20,
      }))
      await oldRequest.promise
    })
    expect(screen.getByText('Current customer')).toBeVisible()
    expect(screen.queryByText('Stale customer')).not.toBeInTheDocument()
  })

  it('purges records, funnel counts and the open drawer after authorization loss', async () => {
    const current = record('11111111-1111-4111-8111-111111111111', 'Sensitive Customer', 'KYC_OPEN')
    let unauthorized = false
    vi.stubGlobal('fetch', routedFetch({
      funnel: () => Promise.resolve(response(unauthorized ? 401 : 200, unauthorized ? { error: 'unauthorized' } : FUNNEL)),
      records: () => Promise.resolve(response(unauthorized ? 401 : 200, unauthorized
        ? { error: 'unauthorized' }
        : { items: [current], total: 1, page: 0, size: 20 })),
      drafts: () => Promise.resolve(response(unauthorized ? 401 : 200, unauthorized
        ? { error: 'unauthorized' }
        : { items: [draft({ legalName: 'Sensitive Applicant' })], total: 1, page: 0, size: 10 })),
    }))

    renderPage()
    const row = await screen.findByRole('row', { name: /Sensitive Customer/ })
    fireEvent.click(row)
    expect(screen.getByRole('dialog')).toHaveTextContent('Sensitive Customer')
    unauthorized = true
    fireEvent.click(document.querySelector<HTMLButtonElement>('[aria-label="Refresh onboarding"]')!)

    await waitFor(() => expect(screen.queryByText('Sensitive Customer')).not.toBeInTheDocument())
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.queryByText('Sensitive Applicant')).not.toBeInTheDocument()
    expect(screen.getAllByText(/session has expired|relace vypršela/)).toHaveLength(3)
  })
})

describe('unfinished sign-ups', () => {
  const show = (drafts: () => Promise<Response>) => vi.stubGlobal('fetch', routedFetch({
    funnel: () => Promise.resolve(response(200, FUNNEL)),
    records: () => Promise.resolve(response(200, RECORDS)),
    drafts,
  }))

  it('shows the step number and the details entered so far, and follows Refresh', async () => {
    let items = [draft({ step: 'IDENTITY', stepNumber: 2 })]
    show(() => Promise.resolve(response(200, { items, total: 1, page: 0, size: 10 })))
    renderPage()

    const section = await screen.findByRole('region', { name: 'Unfinished sign-ups (1)' })
    expect(within(section).getByText('Step 2 of 5: Name')).toBeVisible()
    expect(within(section).getAllByText('Not entered yet')).toHaveLength(2)

    items = [draft({ legalName: 'Jana Nováková' })]
    await waitFor(() => expect(screen.getByRole('button', { name: 'Refresh onboarding' })).not.toBeDisabled())
    fireEvent.click(screen.getByRole('button', { name: 'Refresh onboarding' }))
    expect(await within(section).findByText('Jana Nováková')).toBeVisible()
    expect(within(section).getByText('Step 3 of 5: Email')).toBeVisible()
  })

  it('says so when there are none, and never claims none when the request failed', async () => {
    show(() => Promise.resolve(response(200, DRAFTS)))
    renderPage()
    expect(await screen.findByText('No unfinished sign-ups.')).toBeVisible()
    cleanup()

    show(() => Promise.reject(new Error('network down')))
    renderPage()
    expect(await screen.findByText(/onboarding-service/i)).toBeVisible()
    expect(screen.queryByText('No unfinished sign-ups.')).not.toBeInTheDocument()
  })

  it('refuses a malformed answer instead of showing part of it', () => {
    expect(parseOnboardingDraftPage({ items: [draft({})], total: 1 })?.items).toHaveLength(1)
    expect(parseOnboardingDraftPage({ items: [draft({ step: 'DONE' })], total: 1 })).toBeNull()
    expect(parseOnboardingDraftPage({ items: [], total: -1 })).toBeNull()
  })
})
