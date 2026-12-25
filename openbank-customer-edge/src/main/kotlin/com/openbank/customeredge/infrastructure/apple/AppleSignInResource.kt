// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.apple

import com.fasterxml.jackson.annotation.JsonProperty
import com.openbank.customeredge.infrastructure.webauthn.DeviceSessionStore
import com.openbank.customeredge.infrastructure.webauthn.EnrollmentTicketService
import com.openbank.customeredge.infrastructure.webauthn.TokenPairDto
import com.openbank.customeredge.infrastructure.webauthn.WebAuthnKeycloakClient
import io.smallrye.common.annotation.Blocking
import jakarta.annotation.security.PermitAll
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.HeaderParam
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response

data class AppleNonceDto(val nonce: String)

data class AppleSessionRequestDto(@JsonProperty("identity_token") val identityToken: String?)

data class AppleLinkRequiredDto(@JsonProperty("link_ticket") val linkTicket: String)

data class AppleLinkRequestDto(@JsonProperty("link_ticket") val linkTicket: String?)

/**
 * Sign in with Apple for the native app. It ends in the same session as a passkey login
 * ([WebAuthnKeycloakClient.impersonate] plus a device session), so refresh and revoke are the
 * existing `/webauthn/session` routes.
 *
 * 1. [nonce], which the app passes to Apple unchanged.
 * 2. [session] with Apple's identity token: a linked Apple ID gets a session, a new one gets a link
 *    ticket and goes through `/onboarding/start`.
 * 3. [link] with the link ticket and the enrollment ticket from `/onboarding/start`.
 *
 * Its own class without `@RolesAllowed`, for the reason given on
 * [com.openbank.customeredge.infrastructure.webauthn.WebAuthnResource]: the bearer in [link] is not
 * a JWT.
 */
@Path("/customer/v1/apple")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
class AppleSignInResource(
    private val verifier: AppleIdentityTokenVerifier,
    private val store: AppleSignInStore,
    private val enrollmentTickets: EnrollmentTicketService,
    private val keycloak: WebAuthnKeycloakClient,
    private val deviceSessions: DeviceSessionStore,
) {

    @POST
    @Path("/nonce")
    @PermitAll
    @Blocking
    fun nonce(): Response {
        if (!verifier.enabled()) return notConfigured()
        return Response.ok(AppleNonceDto(store.issueNonce())).build()
    }

    @POST
    @Path("/session")
    @PermitAll
    @Blocking
    fun session(request: AppleSessionRequestDto): Response {
        if (!verifier.enabled()) return notConfigured()
        val token = request.identityToken?.takeIf { it.isNotBlank() }
            ?: return error(Response.Status.BAD_REQUEST, "identity_token is required")
        val identity = when (val result = verifier.verify(token)) {
            is AppleTokenResult.Verified -> result.identity
            AppleTokenResult.Rejected -> return error(Response.Status.UNAUTHORIZED, "Invalid Apple identity token")
            AppleTokenResult.KeysUnavailable ->
                return error(Response.Status.SERVICE_UNAVAILABLE, "Apple sign-in is temporarily unavailable")
        }
        if (!store.consumeNonce(identity.nonce)) {
            return error(Response.Status.UNAUTHORIZED, "Unknown, expired or used nonce")
        }
        val customer = store.find(identity.subject)
            ?: return Response.accepted(AppleLinkRequiredDto(store.issueLinkTicket(identity.subject))).build()
        return sessionFor(customer)
    }

    @POST
    @Path("/link")
    @PermitAll
    @Blocking
    fun link(@HeaderParam("Authorization") authorization: String?, request: AppleLinkRequestDto): Response {
        if (!verifier.enabled()) return notConfigured()
        val partyId = authorization?.removePrefix("Bearer ")?.trim()?.let(enrollmentTickets::verify)
            ?: return error(Response.Status.UNAUTHORIZED, "Invalid or expired enrollment ticket")
        val ticket = request.linkTicket?.takeIf { it.isNotBlank() }
            ?: return error(Response.Status.BAD_REQUEST, "link_ticket is required")
        val subject = store.subjectOf(ticket)
            ?: return error(Response.Status.UNAUTHORIZED, "Unknown or expired link ticket")

        // Same synthetic address as passkey enrolment, so one party never gets two Keycloak users.
        val keycloakUserId = keycloak.ensureUser(
            email = "party+$partyId@openbank.internal",
            partyId = partyId,
            displayName = "OpenBank Customer",
        )
        val linked = store.linkIfAbsent(subject, LinkedCustomer(partyId, keycloakUserId))
        // The ticket is spent only here, so a call that failed on Keycloak above can be repeated.
        store.discardLinkTicket(ticket)
        if (linked.partyId != partyId) {
            return error(Response.Status.CONFLICT, "This Apple ID already belongs to another customer")
        }
        return sessionFor(linked)
    }

    private fun sessionFor(customer: LinkedCustomer): Response {
        val (accessToken, refreshToken) = keycloak.impersonate(customer.keycloakUserId)
        val deviceSessionId = deviceSessions.issue(customer.keycloakUserId)
        return Response.ok(TokenPairDto(accessToken, refreshToken, deviceSessionId)).build()
    }

    private fun notConfigured() = error(Response.Status.SERVICE_UNAVAILABLE, "Sign in with Apple is not configured")

    private fun error(status: Response.Status, message: String): Response =
        Response.status(status).entity(mapOf("error" to message)).build()
}
