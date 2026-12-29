// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.rest

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.openbank.customeredge.infrastructure.onboarding.OnboardingDrafts
import io.smallrye.common.annotation.Blocking
import jakarta.annotation.security.PermitAll
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import java.util.UUID

/**
 * Saves an unfinished sign-up step by step, so that staff see it before the customer exists.
 *
 * Anonymous like `/onboarding/start`, because there is no session yet. The random draft id is all
 * that protects a draft, so it only allows replacing or deleting: nothing stored is ever returned.
 * These details never go into the funnel events, which are anonymous and kept for years.
 */
@Path("/customer/v1/onboarding/drafts/{draftId}")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
class OnboardingDraftResource(private val drafts: OnboardingDrafts, private val mapper: ObjectMapper) {

    @PUT
    @PermitAll
    @Blocking
    fun saveDraft(@PathParam("draftId") draftId: String, body: String): Response {
        val id = draftIdOrNull(draftId) ?: return answer(BAD_REQUEST)
        if (body.length > MAX_BODY_CHARS) return answer(PAYLOAD_TOO_LARGE)
        val node = runCatching { mapper.readTree(body) }.getOrNull()?.takeIf(JsonNode::isObject)
            ?: return answer(BAD_REQUEST)
        val values = FIELDS.associateWith { node.get(it)?.takeUnless(JsonNode::isNull) }
        if (values.values.any { it != null && !it.isTextual }) return answer(BAD_REQUEST)
        return answer(drafts.save(id, values.mapValues { it.value?.textValue() }))
    }

    @DELETE
    @PermitAll
    @Blocking
    fun deleteDraft(@PathParam("draftId") draftId: String): Response =
        answer(draftIdOrNull(draftId)?.let(drafts::delete) ?: BAD_REQUEST)

    private fun answer(status: Int): Response = Response.status(status).apply {
        ERRORS[status]?.let { entity(mapOf("error" to it)).type(MediaType.APPLICATION_JSON) }
    }.build()

    companion object {
        private const val MAX_BODY_CHARS = 4_096
        private const val BAD_REQUEST = 400
        private const val PAYLOAD_TOO_LARGE = 413
        private val FIELDS = listOf("step", "noticeVersion", "legalName", "email")
        private val DRAFT_ID = Regex("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")
        private val ERRORS = mapOf(
            BAD_REQUEST to "Invalid draft",
            PAYLOAD_TOO_LARGE to "Request body too large",
            Response.Status.GONE.statusCode to "This draft was deleted or already registered",
            Response.Status.SERVICE_UNAVAILABLE.statusCode to "Saving unfinished sign-ups is switched off",
            Response.Status.BAD_GATEWAY.statusCode to "The draft could not be stored or deleted",
        )

        /** `UUID.fromString` alone also accepts shortened forms. */
        internal fun draftIdOrNull(value: String?): UUID? = value?.takeIf(DRAFT_ID::matches)?.let(UUID::fromString)
    }
}
