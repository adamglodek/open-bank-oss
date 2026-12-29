// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

'use client'

import { useEffect, useState } from 'react'
import { DataUnavailable, type UnavailableKind } from '@/components/feedback/DataUnavailable'
import { bi, pick, type Bilingual } from '@/lib/i18n/bilingual'
import { useLanguage } from '@/lib/i18n/LanguageContext'
import {
  DRAFT_PAGE_SIZE,
  parseOnboardingDraftPage,
  type DraftStep,
  type OnboardingDraftPage,
} from '@/lib/onboarding/drafts'
import { classifyBffFailure, svcUrl } from '@/lib/services/bff'

const STEP_LABEL: Record<DraftStep, Bilingual> = {
  WELCOME: bi('Úvod', 'Welcome'),
  IDENTITY: bi('Jméno', 'Name'),
  EMAIL: bi('E-mail', 'Email'),
  AGREEMENT: bi('Souhlas s podmínkami', 'Agreement'),
}

type Result = OnboardingDraftPage | { unavailable: UnavailableKind }

async function fetchDrafts(page: number): Promise<Result> {
  try {
    const url = svcUrl('onboarding-service', '/api/v1/onboarding/drafts', {
      page: String(page), size: String(DRAFT_PAGE_SIZE),
    })
    const res = await fetch(url, { signal: AbortSignal.timeout(5000) })
    if (!res.ok) return { unavailable: await classifyBffFailure(res) }
    return parseOnboardingDraftPage(await res.json()) ?? { unavailable: 'error' }
  } catch {
    return { unavailable: 'unreachable' }
  }
}

/** People who started to sign up and are not customers yet. Reloads when `refreshKey` changes. */
export function UnfinishedSignUps({ refreshKey }: { refreshKey: number }) {
  const { t, language } = useLanguage()
  const [page, setPage] = useState(0)
  const [result, setResult] = useState<Result | null>(null)

  useEffect(() => {
    let current = true
    void fetchDrafts(page).then(next => { if (current) setResult(next) })
    return () => { current = false }
  }, [page, refreshKey])

  const dateLocale = language === 'cs' ? 'cs-CZ' : 'en-GB'
  const title = t('Nedokončené registrace', 'Unfinished sign-ups')
  const missing = <span style={{ color: 'var(--text-muted)', fontStyle: 'italic' }}>{t('Zatím nezadáno', 'Not entered yet')}</span>
  const drafts = result && 'items' in result ? result : null

  return (
    <section aria-labelledby="unfinished-sign-ups" aria-busy={result === null} className="card" style={{ overflow: 'hidden', marginBottom: '20px' }}>
      <div style={{ padding: '14px 20px' }}>
        <h2 id="unfinished-sign-ups" style={{ margin: 0, fontSize: '14px', fontWeight: 600 }}>
          {drafts ? `${title} (${drafts.total})` : title}
        </h2>
        <p style={{ margin: '4px 0 0', fontSize: '12px', color: 'var(--text-muted)' }}>
          {t('Ještě nejsou klienty. Údaje jsou neověřené, tak jak je lidé zadali.', 'Not customers yet. Details are shown as entered and are not verified.')}
        </p>
      </div>
      {result && 'unavailable' in result && (
        <DataUnavailable kind={result.unavailable} service="Onboarding-service" feature={title} lang={language} dense />
      )}
      {drafts && drafts.total === 0 && (
        <p style={{ margin: 0, padding: '0 20px 16px', fontSize: '13px' }}>
          {t('Žádné nedokončené registrace.', 'No unfinished sign-ups.')}
        </p>
      )}
      {drafts && drafts.items.length > 0 && (
        <table className="data-table">
          <thead>
            <tr>
              <th>{t('Jméno', 'Name')}</th>
              <th>{t('E-mail', 'Email')}</th>
              <th>{t('Krok', 'Step')}</th>
              <th>{t('Zahájeno', 'Started')}</th>
              <th>{t('Poslední změna', 'Last change')}</th>
            </tr>
          </thead>
          <tbody>
            {drafts.items.map(draft => {
              const label = pick(STEP_LABEL[draft.step], language)
              return (
                <tr key={`${draft.createdAt} ${draft.updatedAt}`}>
                  <td style={{ fontWeight: 500 }}>{draft.legalName ?? missing}</td>
                  <td>{draft.email ?? missing}</td>
                  <td>
                    <span className="pill" style={{ background: 'var(--surface-2)', color: 'var(--text-secondary)' }}>
                      {t(`Krok ${draft.stepNumber} z ${draft.stepCount}: ${label}`, `Step ${draft.stepNumber} of ${draft.stepCount}: ${label}`)}
                    </span>
                  </td>
                  <td style={{ color: 'var(--text-muted)', fontSize: '12px' }}>{new Date(draft.createdAt).toLocaleString(dateLocale)}</td>
                  <td style={{ color: 'var(--text-muted)', fontSize: '12px' }}>{new Date(draft.updatedAt).toLocaleString(dateLocale)}</td>
                </tr>
              )
            })}
          </tbody>
        </table>
      )}
      {drafts && (page > 0 || drafts.total > DRAFT_PAGE_SIZE) && (
        <div style={{ padding: '12px 20px', borderTop: '1px solid var(--border)', display: 'flex', gap: '8px' }}>
          <button type="button" className="btn btn-secondary" disabled={page === 0} onClick={() => setPage(p => p - 1)}
            aria-label={t('Novější nedokončené registrace', 'Newer unfinished sign-ups')}>
            {t('← Novější', '← Newer')}
          </button>
          <button type="button" className="btn btn-secondary" disabled={(page + 1) * DRAFT_PAGE_SIZE >= drafts.total} onClick={() => setPage(p => p + 1)}
            aria-label={t('Starší nedokončené registrace', 'Older unfinished sign-ups')}>
            {t('Starší →', 'Older →')}
          </button>
        </div>
      )}
    </section>
  )
}
