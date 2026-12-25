// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.apple

import com.openbank.customeredge.infrastructure.webauthn.DeviceSessionStore
import com.openbank.customeredge.infrastructure.webauthn.EnrollmentTicketService
import com.openbank.customeredge.infrastructure.webauthn.TokenPairDto
import com.openbank.customeredge.infrastructure.webauthn.WebAuthnKeycloakClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AppleSignInResourceTest {

    private val verifier = mockk<AppleIdentityTokenVerifier>()
    private val store = mockk<AppleSignInStore>(relaxUnitFun = true)
    private val tickets = mockk<EnrollmentTicketService>()
    private val keycloak = mockk<WebAuthnKeycloakClient>()
    private val deviceSessions = mockk<DeviceSessionStore>()
    private val resource = AppleSignInResource(verifier, store, tickets, keycloak, deviceSessions)
    private val customer = LinkedCustomer("party-1", "kc-1")

    @BeforeEach
    fun setUp() {
        every { verifier.enabled() } returns true
        every { verifier.verify("token") } returns AppleTokenResult.Verified(AppleIdentity("apple-sub", "n"))
        every { store.consumeNonce("n") } returns true
        every { tickets.verify(any()) } returns null
        every { tickets.verify("enrol") } returns "party-1"
        every { store.subjectOf("link") } returns "apple-sub"
        every { keycloak.ensureUser(any(), "party-1", any()) } returns "kc-1"
        every { keycloak.impersonate("kc-1") } returns ("access" to "refresh")
        every { deviceSessions.issue("kc-1") } returns "device"
    }

    @Test
    fun `every route answers 503 while no audience is configured`() {
        every { verifier.enabled() } returns false
        assertThat(resource.nonce().status).isEqualTo(503)
        assertThat(resource.session(AppleSessionRequestDto("token")).status).isEqualTo(503)
        assertThat(resource.link("Bearer enrol", AppleLinkRequestDto("link")).status).isEqualTo(503)
    }

    @Test
    fun `a linked Apple ID gets the same session as a passkey login`() {
        every { store.find("apple-sub") } returns customer
        val response = resource.session(AppleSessionRequestDto("token"))
        assertThat(response.status).isEqualTo(200)
        assertThat(response.entity).isEqualTo(TokenPairDto("access", "refresh", "device"))
    }

    @Test
    fun `a new Apple ID gets a link ticket and no session`() {
        every { store.find("apple-sub") } returns null
        every { store.issueLinkTicket("apple-sub") } returns "link"
        val response = resource.session(AppleSessionRequestDto("token"))
        assertThat(response.status).isEqualTo(202)
        assertThat(response.entity).isEqualTo(AppleLinkRequiredDto("link"))
        verify(exactly = 0) { keycloak.impersonate(any()) }
    }

    @Test
    fun `a replayed nonce gets no session even for a linked Apple ID`() {
        every { store.consumeNonce("n") } returns false
        every { store.find("apple-sub") } returns customer
        assertThat(resource.session(AppleSessionRequestDto("token")).status).isEqualTo(401)
        verify(exactly = 0) { keycloak.impersonate(any()) }
    }

    @Test
    fun `a rejected token is 401, unavailable keys 503 and a missing token 400`() {
        every { verifier.verify("bad") } returns AppleTokenResult.Rejected
        every { verifier.verify("later") } returns AppleTokenResult.KeysUnavailable
        assertThat(resource.session(AppleSessionRequestDto("bad")).status).isEqualTo(401)
        assertThat(resource.session(AppleSessionRequestDto("later")).status).isEqualTo(503)
        assertThat(resource.session(AppleSessionRequestDto(null)).status).isEqualTo(400)
        verify(exactly = 0) { store.consumeNonce(any()) }
    }

    @Test
    fun `linking a new customer returns a session and spends the ticket`() {
        every { store.linkIfAbsent("apple-sub", customer) } returns customer
        val response = resource.link("Bearer enrol", AppleLinkRequestDto("link"))
        assertThat(response.status).isEqualTo(200)
        assertThat(response.entity).isEqualTo(TokenPairDto("access", "refresh", "device"))
        verify { store.discardLinkTicket("link") }
    }

    @Test
    fun `an Apple ID linked to another customer is not moved and gets no session`() {
        every { store.linkIfAbsent("apple-sub", customer) } returns LinkedCustomer("party-2", "kc-2")
        assertThat(resource.link("Bearer enrol", AppleLinkRequestDto("link")).status).isEqualTo(409)
        verify(exactly = 0) { keycloak.impersonate(any()) }
    }

    @Test
    fun `linking needs both tickets`() {
        every { store.subjectOf("expired") } returns null
        assertThat(resource.link(null, AppleLinkRequestDto("link")).status).isEqualTo(401)
        assertThat(resource.link("Bearer forged", AppleLinkRequestDto("link")).status).isEqualTo(401)
        assertThat(resource.link("Bearer enrol", AppleLinkRequestDto("expired")).status).isEqualTo(401)
        assertThat(resource.link("Bearer enrol", AppleLinkRequestDto(null)).status).isEqualTo(400)
        verify(exactly = 0) { store.linkIfAbsent(any(), any()) }
    }

    @Test
    fun `the link ticket survives a Keycloak failure so the call can be repeated`() {
        every { keycloak.ensureUser(any(), any(), any()) } throws IllegalStateException("down")
        assertThatThrownBy { resource.link("Bearer enrol", AppleLinkRequestDto("link")) }
            .isInstanceOf(IllegalStateException::class.java)
        verify(exactly = 0) { store.discardLinkTicket(any()) }
    }
}
