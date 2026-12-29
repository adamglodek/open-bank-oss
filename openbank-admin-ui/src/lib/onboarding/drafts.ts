// SPDX-License-Identifier: Apache-2.0

export const DRAFT_STEPS = ['WELCOME', 'IDENTITY', 'EMAIL', 'AGREEMENT'] as const
export const DRAFT_PAGE_SIZE = 10

export type DraftStep = typeof DRAFT_STEPS[number]

/** A sign-up with no customer yet. Name and email are as typed, unverified. */
export interface OnboardingDraft {
  step: DraftStep
  stepNumber: number
  stepCount: number
  legalName: string | null
  email: string | null
  createdAt: string
  updatedAt: string
}

export interface OnboardingDraftPage {
  items: OnboardingDraft[]
  total: number
}

const count = (value: unknown): value is number => Number.isSafeInteger(value) && (value as number) >= 0
const textOrNull = (value: unknown) => value === null || typeof value === 'string'
const instant = (value: unknown) => typeof value === 'string' && Number.isFinite(Date.parse(value))

function isDraft(value: unknown): value is OnboardingDraft {
  if (typeof value !== 'object' || value === null) return false
  const draft = value as Record<string, unknown>
  return DRAFT_STEPS.includes(draft.step as DraftStep) &&
    count(draft.stepNumber) && count(draft.stepCount) &&
    textOrNull(draft.legalName) && textOrNull(draft.email) &&
    instant(draft.createdAt) && instant(draft.updatedAt)
}

export function parseOnboardingDraftPage(value: unknown): OnboardingDraftPage | null {
  if (typeof value !== 'object' || value === null) return null
  const { items, total } = value as Record<string, unknown>
  if (!Array.isArray(items) || !count(total) || !items.every(isDraft)) return null
  return { items, total }
}
