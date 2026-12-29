// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.application.port.out

import com.openbank.onboarding.domain.model.OnboardingDraft
import java.time.Instant
import java.util.UUID

/** Outbound port: unfinished sign-ups, kept apart from customers. */
interface OnboardingDraftRepository {

    /** Creates or replaces the draft. Returns false, storing nothing, if the draft was closed. */
    suspend fun save(draft: OnboardingDraft): Boolean

    /**
     * Erases the name and email and keeps only the id, so that a late [save] cannot bring the draft
     * back. An unknown id is closed too: the delete may overtake the save.
     */
    suspend fun close(draftId: UUID, at: Instant)

    /** Open drafts changed at or after [since], latest change first. */
    suspend fun listOpen(since: Instant, page: Int, size: Int): List<OnboardingDraft>

    suspend fun countOpen(since: Instant): Long

    /** Deletes every row, open or closed, last changed before [cutoff]. Returns how many. */
    suspend fun deleteUnchangedSince(cutoff: Instant): Int
}
