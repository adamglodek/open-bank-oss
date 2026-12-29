// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.domain.model

import java.time.Instant
import java.util.UUID

/** The app screens before the customer exists. The person leaves the draft at the end of the last one. */
enum class DraftStep {
    WELCOME,
    IDENTITY,
    EMAIL,
    AGREEMENT,
    ;

    /** As shown to the person, counted from 1 in the order above. */
    val number: Int get() = ordinal + 1

    companion object {
        /** Screens in the whole sign-up, including the one after the customer is created. */
        const val TOTAL = 5
    }
}

/**
 * A sign-up that has no customer yet: the step reached and what the person has entered so far.
 *
 * The values are typed by an anonymous caller and shown to staff, so everything that could disguise
 * them on screen (control and text-direction characters) is refused, not cleaned.
 */
data class OnboardingDraft(
    val draftId: UUID,
    val step: DraftStep,
    val noticeVersion: String,
    val legalName: String?,
    val email: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    init {
        require(NOTICE_VERSION.matches(noticeVersion)) { "noticeVersion is missing or malformed" }
        requireShowable("legalName", legalName, MAX_NAME_LENGTH)
        requireShowable("email", email, MAX_EMAIL_LENGTH)
    }

    private fun requireShowable(field: String, value: String?, maxLength: Int) {
        if (value == null) return
        require(value.length <= maxLength) { "$field must not exceed $maxLength characters" }
        require(value.none { it.isISOControl() || it in TEXT_DIRECTION }) { "$field contains control characters" }
    }

    companion object {
        const val MAX_NAME_LENGTH = 200
        const val MAX_EMAIL_LENGTH = 254
        private val NOTICE_VERSION = Regex("^[A-Za-z0-9._-]{1,32}$")
        private val TEXT_DIRECTION = ('\u202A'..'\u202E') + ('\u2066'..'\u2069') + listOf('\u200E', '\u200F')
    }
}
