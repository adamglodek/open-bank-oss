// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

'use client'

// What people do in the app, from first open to KYC (/api/onboarding/app-usage). The Conversion page
// next door covers the onboarding steps; this one also covers everything before and around them.

import { useCallback, useEffect, useState } from 'react'
import Link from 'next/link'
import { ArrowLeft, RefreshCw, Smartphone } from 'lucide-react'
import { DataUnavailable } from '@/components/feedback/DataUnavailable'
import { PageHeader } from '@/components/ui/PageHeader'
import { useLanguage } from '@/lib/i18n/LanguageContext'
import { bi, pick, type Bilingual } from '@/lib/i18n/bilingual'
import type { AppMilestone, AppUsage } from '@/lib/onboarding/appUsage'

const MILESTONE_LABEL: Record<AppMilestone, Bilingual> = {
  opened: bi('Otevřeli aplikaci', 'Opened the app'),
  offer_viewed: bi('Viděli nabídku', 'Saw an offer'),
  offer_tapped: bi('Klepli na nabídku', 'Tapped an offer'),
  onboarding_started: bi('Začali onboarding', 'Started onboarding'),
  onboarding_completed: bi('Dokončili onboarding', 'Finished onboarding'),
  kyc_started: bi('Začali KYC', 'Started KYC'),
  kyc_completed: bi('Dokončili KYC', 'Finished KYC'),
}

const isoDay = (date: Date) => date.toISOString().slice(0, 10)

function duration(seconds: number | null): string {
  if (seconds === null) return '—'
  if (seconds < 60) return `${seconds} s`
  return `${Math.floor(seconds / 60)} min ${Math.round(seconds % 60)} s`
}

type State = { usage: AppUsage | null; failure: 'unreachable' | 'unauthorized' | null; loading: boolean }

export default function AppUsagePage() {
  const { t, language } = useLanguage()
  const [to, setTo] = useState(() => isoDay(new Date()))
  const [from, setFrom] = useState(() => isoDay(new Date(Date.now() - 30 * 864e5)))
  const [reload, setReload] = useState(0)
  const [state, setState] = useState<State>({ usage: null, failure: null, loading: true })

  useEffect(() => {
    const controller = new AbortController()
    async function load() {
      setState(previous => ({ ...previous, loading: true }))
      try {
        const res = await fetch(`/api/onboarding/app-usage?from=${from}&to=${to}`, { signal: controller.signal })
        if (res.status === 401 || res.status === 403) {
          setState({ usage: null, failure: 'unauthorized', loading: false })
          return
        }
        if (!res.ok) throw new Error('app usage unavailable')
        setState({ usage: await res.json(), failure: null, loading: false })
      } catch {
        if (!controller.signal.aborted) setState({ usage: null, failure: 'unreachable', loading: false })
      }
    }
    void load()
    return () => controller.abort()
  }, [from, to, reload])

  const refresh = useCallback(() => setReload(n => n + 1), [])
  const { usage, failure, loading } = state
  const title = t('Používání aplikace', 'App usage')

  return (
    <div>
      <PageHeader
        icon={<Smartphone size={18} aria-hidden="true" />}
        title={title}
        subtitle={t('Od prvního otevření po KYC, jen zákazníci, kteří souhlasili s analytikou', 'From first open to KYC, only customers who agreed to analytics')}
        breadcrumb={<div className="breadcrumb"><span>OpenBank</span><span className="breadcrumb-sep">/</span><Link href="/onboarding" style={{ color: 'inherit', textDecoration: 'none' }}>{t('Onboarding', 'Onboarding')}</Link><span className="breadcrumb-sep">/</span><span className="breadcrumb-current">{title}</span></div>}
        actions={<div style={{ display: 'flex', alignItems: 'flex-end', gap: '8px' }}>
          <DayInput label={t('Od', 'From')} value={from} max={to} onChange={setFrom} />
          <DayInput label={t('Do', 'To')} value={to} min={from} max={isoDay(new Date())} onChange={setTo} />
          <button className="btn btn-secondary" type="button" onClick={refresh} disabled={loading} aria-busy={loading}>
            <RefreshCw size={13} aria-hidden="true" style={{ animation: loading ? 'spin 1s linear infinite' : 'none' }} />
            {t('Obnovit', 'Refresh')}
          </button>
        </div>}
      />

      <div style={{ marginBottom: '16px' }}>
        <Link href="/onboarding" className="btn btn-secondary" style={{ textDecoration: 'none', fontSize: '12px' }}>
          <ArrowLeft size={13} aria-hidden="true" /> {t('Zpět na cockpit', 'Back to cockpit')}
        </Link>
      </div>

      {usage && usage.activeInstalls > 0 ? (
        <div aria-busy={loading} style={{ display: 'grid', gap: '20px' }}>
          <Milestones usage={usage} />
          <Section title={t('Nabídky', 'Offers')}
            head={[t('Nabídka', 'Offer'), t('Zobrazení', 'Views'), t('Instalace', 'Installs'), t('Z toho kleplo', 'Of those, tapped'), t('Medián času', 'Median time')]}
            rows={usage.offers.map(o => [o.offer, o.views, o.installs, o.tappedInstalls, duration(o.medianSeconds)])} />
          <Section title={t('Obrazovky', 'Screens')}
            note={t('Poslední obrazovka: kolik návštěv na ní skončilo.', 'Last screen: how many visits ended there.')}
            head={[t('Obrazovka', 'Screen'), t('Zobrazení', 'Views'), t('Instalace', 'Installs'), t('Medián času', 'Median time'), t('Poslední obrazovka', 'Last screen')]}
            rows={usage.screens.map(s => [s.screen, s.views, s.installs, duration(s.medianSeconds), s.lastSeen])} />
          <Section title={t('Klepnutí', 'Taps')}
            head={[t('Obrazovka', 'Screen'), t('Prvek', 'Element'), t('Klepnutí', 'Taps'), t('Instalace', 'Installs')]}
            rows={usage.taps.map(p => [p.screen, p.element, p.taps, p.installs])} />
        </div>
      ) : loading ? (
        <div role="status" className="card" style={{ padding: '48px', textAlign: 'center', color: 'var(--text-muted)' }}>
          {t('Načítám používání aplikace', 'Loading app usage')}
        </div>
      ) : (
        <div className="card" style={{ padding: 0 }}>
          <DataUnavailable kind={failure ?? 'no_data'} service="Analytics-sink (ClickHouse)" feature={title} lang={language}
            detail={failure ? undefined : t('V tomto období aplikaci neotevřel nikdo, kdo souhlasil s analytikou.', 'Nobody who agreed to analytics opened the app in this period.')} />
        </div>
      )}
    </div>
  )
}

function Milestones({ usage }: { usage: AppUsage }) {
  const { t, language } = useLanguage()
  const opened = usage.milestones[0]?.installs ?? 0
  return (
    <div className="card" style={{ padding: '16px 20px' }}>
      <h2 style={{ margin: '0 0 4px', fontSize: '14px', fontWeight: 600 }}>{t('Kam se dostali', 'How far people got')}</h2>
      <p style={{ margin: '0 0 12px', fontSize: '12px', color: 'var(--text-muted)' }}>
        {t(
          `Instalace poprvé otevřené v tomto období. Celkem aktivních: ${usage.activeInstalls}, návštěv: ${usage.sessions}.`,
          `Installs first opened in this period. Active in total: ${usage.activeInstalls}, visits: ${usage.sessions}.`,
        )}
      </p>
      <dl style={{ margin: 0, display: 'grid', gap: '8px' }}>
        {usage.milestones.map(({ milestone, installs }) => {
          const share = opened > 0 ? Math.round((installs / opened) * 100) : 0
          return (
            <div key={milestone} style={{ display: 'grid', gridTemplateColumns: '180px 1fr 90px', gap: '10px', alignItems: 'center', fontSize: '12px' }}>
              <dt style={{ color: 'var(--text-secondary)' }}>{pick(MILESTONE_LABEL[milestone], language)}</dt>
              <dd aria-hidden="true" style={{ margin: 0, height: '16px' }}>
                <div style={{ width: `${share}%`, height: '100%', background: 'var(--accent)', borderRadius: '0 4px 4px 0' }} />
              </dd>
              <dd style={{ margin: 0, textAlign: 'right', fontVariantNumeric: 'tabular-nums' }}><strong>{installs}</strong> ({share} %)</dd>
            </div>
          )
        })}
      </dl>
    </div>
  )
}

function Section({ title, note, head, rows }: { title: string; note?: string; head: string[]; rows: (string | number)[][] }) {
  const { language } = useLanguage()
  return (
    <div className="card" style={{ padding: '16px 20px' }}>
      <h2 style={{ margin: '0 0 8px', fontSize: '14px', fontWeight: 600 }}>{title}</h2>
      {note && <p style={{ margin: '0 0 12px', fontSize: '12px', color: 'var(--text-muted)' }}>{note}</p>}
      {rows.length === 0 ? <DataUnavailable kind="no_data" feature={title} lang={language} dense /> : (
        <div style={{ overflowX: 'auto' }}>
          <table className="table">
            <thead><tr>{head.map(label => <th key={label} scope="col">{label}</th>)}</tr></thead>
            <tbody>{rows.map(row => <tr key={row.slice(0, 2).join('/')}>{row.map((cell, i) => <td key={head[i]}>{cell}</td>)}</tr>)}</tbody>
          </table>
        </div>
      )}
    </div>
  )
}

function DayInput({ label, value, min, max, onChange }: { label: string; value: string; min?: string; max: string; onChange: (day: string) => void }) {
  return (
    <label style={{ display: 'flex', flexDirection: 'column', gap: '2px', fontSize: '11px', color: 'var(--text-muted)' }}>
      {label}
      <input type="date" className="input" style={{ padding: '5px 8px', fontSize: '12px' }} value={value} min={min} max={max}
        onChange={e => { if (e.target.value) onChange(e.target.value) }} />
    </label>
  )
}
