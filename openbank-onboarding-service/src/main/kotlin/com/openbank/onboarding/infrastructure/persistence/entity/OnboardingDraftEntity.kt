// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.infrastructure.persistence.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "onboarding_drafts")
class OnboardingDraftEntity {

    @Id
    @Column(name = "draft_id")
    lateinit var draftId: UUID

    @Column(name = "step")
    var step: String? = null

    @Column(name = "notice_version")
    var noticeVersion: String? = null

    @Column(name = "legal_name")
    var legalName: String? = null

    @Column(name = "email")
    var email: String? = null

    @Column(name = "created_at", nullable = false)
    lateinit var createdAt: Instant

    @Column(name = "updated_at", nullable = false)
    lateinit var updatedAt: Instant

    @Column(name = "closed_at")
    var closedAt: Instant? = null
}
