// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.infrastructure.rest

import com.openbank.libs.authz.Authorize
import com.openbank.libs.security.Roles
import com.openbank.onboarding.application.usecase.OnboardingDraftService
import com.openbank.onboarding.domain.model.DraftStep
import com.openbank.onboarding.domain.model.OnboardingDraft
import jakarta.annotation.security.RolesAllowed
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.DefaultValue
import jakarta.ws.rs.GET
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.QueryParam
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import java.time.Instant
import java.util.UUID

data class OnboardingDraftRequest(
    val step: String? = null,
    val noticeVersion: String? = null,
    val legalName: String? = null,
    val email: String? = null,
)

/** The internal draft id is left out: whoever holds it can change or delete the draft. */
data class OnboardingDraftDto(
    val step: DraftStep,
    val stepNumber: Int,
    val stepCount: Int,
    val legalName: String?,
    val email: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class OnboardingDraftPageDto(val items: List<OnboardingDraftDto>, val total: Long, val page: Int, val size: Int)

/**
 * Unfinished sign-ups, kept apart from [OnboardingResource] because no customer exists yet.
 *
 * customer-edge writes them on behalf of the anonymous app; staff read them in the cockpit.
 */
@Path("/api/v1/onboarding/drafts")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
class OnboardingDraftResource(private val drafts: OnboardingDraftService) {

    @GET
    @RolesAllowed(Roles.VIEWER, Roles.OPERATOR, Roles.ADMIN, Roles.KYC, Roles.COMPLIANCE)
    @Authorize(action = "onboarding.drafts.inspect")
    suspend fun listDrafts(
        @QueryParam("page") @DefaultValue("0") page: Int,
        @QueryParam("size") @DefaultValue("20") size: Int,
    ): Response {
        val result = drafts.list(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE))
        val items = result.items.map {
            OnboardingDraftDto(
                step = it.step,
                stepNumber = it.step.number,
                stepCount = DraftStep.TOTAL,
                legalName = it.legalName,
                email = it.email,
                createdAt = it.createdAt,
                updatedAt = it.updatedAt,
            )
        }
        return Response.ok(OnboardingDraftPageDto(items, result.total, result.page, result.size)).build()
    }

    @PUT
    @Path("/{draftId}")
    @RolesAllowed(Roles.OPERATOR)
    @Authorize(action = "onboarding.draft.save")
    suspend fun saveDraft(@PathParam("draftId") draftId: UUID, body: OnboardingDraftRequest?): Response {
        requireNotNull(body) { "request body is required" }
        val now = drafts.now()
        val draft = OnboardingDraft(
            draftId = draftId,
            step = requireNotNull(DraftStep.entries.firstOrNull { it.name == body.step }) {
                "step must be one of " + DraftStep.entries.joinToString { it.name }
            },
            noticeVersion = body.noticeVersion.orEmpty(),
            legalName = body.legalName?.trim()?.ifEmpty { null },
            email = body.email?.trim()?.ifEmpty { null },
            createdAt = now,
            updatedAt = now,
        )
        return if (drafts.save(draft)) Response.noContent().build() else Response.status(Response.Status.GONE).build()
    }

    @DELETE
    @Path("/{draftId}")
    @RolesAllowed(Roles.OPERATOR)
    @Authorize(action = "onboarding.draft.close")
    suspend fun closeDraft(@PathParam("draftId") draftId: UUID): Response {
        drafts.close(draftId)
        return Response.noContent().build()
    }

    private companion object {
        const val MAX_PAGE_SIZE = 100
    }
}
