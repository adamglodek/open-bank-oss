// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.appevents

import com.fasterxml.jackson.databind.ObjectMapper
import io.smallrye.common.annotation.Blocking
import jakarta.annotation.security.PermitAll
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import java.time.Clock
import java.time.Instant

/**
 * App usage: opens, screens, taps, time on offers. Anonymous because most of it happens before
 * login, and so that it carries no customer id. Neither the caller's address nor a token is read.
 *
 * The app sends events only after the customer agreed to analytics, and says so in every batch. A
 * batch without that is refused: the server cannot check what the customer tapped, but an app
 * version that forgets to ask shows up as 403 instead of collecting data.
 *
 * Its own class without `@RolesAllowed`, for the reason given on
 * [com.openbank.customeredge.infrastructure.rest.OnboardingResource].
 */
@Path("/customer/v1/app/events")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
class AppEventsResource(
    private val publisher: AppEventPublisher,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {

    @POST
    @PermitAll
    @Blocking
    fun record(body: String): Response {
        if (body.length > MAX_BODY_LENGTH) return error(STATUS_PAYLOAD_TOO_LARGE, "Request body too large")
        val node = runCatching { objectMapper.readTree(body) }.getOrNull()?.takeIf { it.isObject }
            ?: return error(STATUS_BAD_REQUEST, "Invalid JSON")
        if (node["analyticsConsent"]?.textValue() != AppEventParser.CONSENT_GRANTED) {
            return error(STATUS_FORBIDDEN, "analyticsConsent must be GRANTED")
        }
        val source = AppEventParser.source(node)
            ?: return error(
                STATUS_BAD_REQUEST,
                "installId, sessionId, consentVersion, platform or appVersion is invalid",
            )
        val events = node["events"]?.takeIf { it.isArray && it.size() in 1..MAX_EVENTS }
            ?: return error(STATUS_BAD_REQUEST, "events must be a list of 1 to $MAX_EVENTS")

        val now = Instant.now(clock)
        val accepted = events.mapNotNull { AppEventParser.event(it, now) }
        accepted.forEach { publisher.emit(source, it) }
        return Response.accepted(
            mapOf("accepted" to accepted.size, "rejected" to events.size() - accepted.size),
        ).build()
    }

    private fun error(status: Int, message: String): Response =
        Response.status(status).entity(mapOf("error" to message)).build()

    private companion object {
        const val MAX_EVENTS = 50
        const val MAX_BODY_LENGTH = 32_768
        const val STATUS_BAD_REQUEST = 400
        const val STATUS_FORBIDDEN = 403
        const val STATUS_PAYLOAD_TOO_LARGE = 413
    }
}
