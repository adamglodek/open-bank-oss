// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.infrastructure.persistence.repository

import com.openbank.onboarding.application.port.out.OnboardingDraftRepository
import com.openbank.onboarding.domain.model.DraftStep
import com.openbank.onboarding.domain.model.OnboardingDraft
import com.openbank.onboarding.infrastructure.persistence.entity.OnboardingDraftEntity
import io.quarkus.hibernate.reactive.panache.Panache
import io.quarkus.hibernate.reactive.panache.kotlin.PanacheRepositoryBase
import io.smallrye.mutiny.coroutines.awaitSuspending
import jakarta.enterprise.context.ApplicationScoped
import java.time.Instant
import java.util.UUID

/** Writes are single statements, so concurrent saves and deletes of one draft cannot interleave. */
@ApplicationScoped
class OnboardingDraftRepositoryImpl :
    OnboardingDraftRepository,
    PanacheRepositoryBase<OnboardingDraftEntity, UUID> {

    override suspend fun save(draft: OnboardingDraft): Boolean = Panache.withTransaction {
        Panache.getSession().flatMap { session ->
            session.createNativeQuery<Any>(SAVE)
                .setParameter("draftId", draft.draftId)
                .setParameter("step", draft.step.name)
                .setParameter("noticeVersion", draft.noticeVersion)
                .setParameter("legalName", draft.legalName)
                .setParameter("email", draft.email)
                .setParameter("createdAt", draft.createdAt)
                .setParameter("updatedAt", draft.updatedAt)
                .executeUpdate()
        }
    }.awaitSuspending() == 1

    override suspend fun close(draftId: UUID, at: Instant) {
        Panache.withTransaction {
            Panache.getSession().flatMap { session ->
                session.createNativeQuery<Any>(CLOSE)
                    .setParameter("draftId", draftId)
                    .setParameter("at", at)
                    .executeUpdate()
            }
        }.awaitSuspending()
    }

    override suspend fun listOpen(since: Instant, page: Int, size: Int): List<OnboardingDraft> = Panache.withSession {
        find("closedAt is null and updatedAt >= ?1 order by updatedAt desc, draftId", since).page(page, size).list()
    }.awaitSuspending().map { it.toDomain() }

    override suspend fun countOpen(since: Instant): Long =
        Panache.withSession { count("closedAt is null and updatedAt >= ?1", since) }.awaitSuspending()

    override suspend fun deleteUnchangedSince(cutoff: Instant): Int =
        Panache.withTransaction { delete("updatedAt < ?1", cutoff) }.awaitSuspending().toInt()

    private companion object {
        const val SAVE = """
            INSERT INTO onboarding_drafts
                (draft_id, step, notice_version, legal_name, email, created_at, updated_at)
            VALUES (:draftId, :step, :noticeVersion, :legalName, :email, :createdAt, :updatedAt)
            ON CONFLICT (draft_id) DO UPDATE SET
                step = EXCLUDED.step, notice_version = EXCLUDED.notice_version,
                legal_name = EXCLUDED.legal_name, email = EXCLUDED.email, updated_at = EXCLUDED.updated_at
            WHERE onboarding_drafts.closed_at IS NULL"""

        const val CLOSE = """
            INSERT INTO onboarding_drafts (draft_id, created_at, updated_at, closed_at)
            VALUES (:draftId, :at, :at, :at)
            ON CONFLICT (draft_id) DO UPDATE SET
                step = NULL, notice_version = NULL, legal_name = NULL, email = NULL,
                updated_at = EXCLUDED.updated_at, closed_at = EXCLUDED.closed_at
            WHERE onboarding_drafts.closed_at IS NULL"""
    }
}

private fun OnboardingDraftEntity.toDomain() = OnboardingDraft(
    draftId = draftId,
    step = DraftStep.valueOf(checkNotNull(step) { "open draft without a step" }),
    noticeVersion = checkNotNull(noticeVersion) { "open draft without a notice version" },
    legalName = legalName,
    email = email,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
