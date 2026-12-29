// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.onboarding

import com.fasterxml.jackson.databind.ObjectMapper
import com.openbank.customeredge.infrastructure.rest.UpstreamClient
import jakarta.enterprise.context.ApplicationScoped
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger
import java.util.Optional
import java.util.UUID

/** Unfinished sign-ups, stored by onboarding-service. The app never gets the stored details back. */
@ApplicationScoped
class OnboardingDrafts(private val upstream: UpstreamClient, private val mapper: ObjectMapper) {

    @ConfigProperty(name = "openbank.edge.onboarding-service-url")
    lateinit var onboardingServiceUrl: Optional<String>

    /** Returns the status for the app: 204 saved, 400 refused, 410 deleted or registered, 502 or 503 not stored. */
    fun save(draftId: UUID, fields: Map<String, String?>): Int = forApp(draftId, SAVE_STATUSES) {
        upstream.put(it, ANONYMOUS_PARTY, mapper.writeValueAsString(fields))
    }

    /** Returns the status for the app: 204 deleted, 502 or 503 not deleted. */
    fun delete(draftId: UUID): Int = forApp(draftId, DELETE_STATUSES) { upstream.delete(it, ANONYMOUS_PARTY) }

    /** The customer exists now, so a failure here must not fail the sign-up. The draft then expires on its own. */
    fun registered(draftId: UUID) {
        if (delete(draftId) != Response.Status.NO_CONTENT.statusCode) {
            LOG.warn("An onboarding draft could not be deleted after registration")
        }
    }

    private fun forApp(draftId: UUID, expected: Set<Int>, call: (String) -> Response): Int {
        val base = onboardingServiceUrl.filter(String::isNotBlank).orElse(null)
            ?: return Response.Status.SERVICE_UNAVAILABLE.statusCode
        return call("$base/api/v1/onboarding/drafts/$draftId").status.takeIf { it in expected }
            ?: Response.Status.BAD_GATEWAY.statusCode
    }

    private companion object {
        val LOG: Logger = Logger.getLogger(OnboardingDrafts::class.java)

        // UpstreamClient always sends the party header. There is no party yet.
        const val ANONYMOUS_PARTY = "onboarding-anonymous"
        val DELETE_STATUSES = setOf(Response.Status.NO_CONTENT.statusCode)
        val SAVE_STATUSES = DELETE_STATUSES +
            setOf(Response.Status.BAD_REQUEST.statusCode, Response.Status.GONE.statusCode)
    }
}
