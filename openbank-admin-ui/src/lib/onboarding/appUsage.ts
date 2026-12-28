// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

export const APP_MILESTONES = [
  'opened', 'offer_viewed', 'offer_tapped', 'onboarding_started', 'onboarding_completed', 'kyc_started', 'kyc_completed',
] as const
export type AppMilestone = (typeof APP_MILESTONES)[number]

export interface AppScreen { screen: string; views: number; installs: number; medianSeconds: number | null; lastSeen: number }
export interface AppOffer { offer: string; views: number; installs: number; tappedInstalls: number; medianSeconds: number | null }
export interface AppTap { screen: string; element: string; taps: number; installs: number }

export interface AppUsage {
  from: string
  to: string
  activeInstalls: number
  sessions: number
  /** Installations first seen in the period, and how many of them ever reached each point. */
  milestones: { milestone: AppMilestone; installs: number }[]
  screens: AppScreen[]
  offers: AppOffer[]
  taps: AppTap[]
}
