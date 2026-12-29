// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.application.usecase

import com.openbank.onboarding.application.port.out.OnboardingDraftRepository
import com.openbank.onboarding.domain.model.OnboardingDraft
import jakarta.enterprise.context.ApplicationScoped
import org.eclipse.microprofile.config.inject.ConfigProperty
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class OnboardingDraftPage(val items: List<OnboardingDraft>, val total: Long, val page: Int, val size: Int)

/** Unfinished sign-ups. One that is older than the retention time is never shown, even before it is deleted. */
@ApplicationScoped
class OnboardingDraftService(
    private val drafts: OnboardingDraftRepository,
    private val clock: Clock,
    @param:ConfigProperty(name = "openbank.onboarding.drafts.retention") private val retention: Duration,
) {
    fun now(): Instant = clock.instant()

    suspend fun save(draft: OnboardingDraft): Boolean = drafts.save(draft)

    suspend fun close(draftId: UUID) = drafts.close(draftId, now())

    suspend fun list(page: Int, size: Int): OnboardingDraftPage {
        val since = now().minus(retention)
        return OnboardingDraftPage(drafts.listOpen(since, page, size), drafts.countOpen(since), page, size)
    }

    suspend fun deleteExpired(): Int = drafts.deleteUnchangedSince(now().minus(retention))
}
