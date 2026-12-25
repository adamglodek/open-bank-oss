// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge

import com.fasterxml.jackson.databind.ObjectMapper
import com.openbank.customeredge.infrastructure.apple.AppleSignInStore
import com.openbank.customeredge.infrastructure.apple.LinkedCustomer
import com.openbank.customeredge.infrastructure.rest.OnboardingResource
import com.openbank.customeredge.infrastructure.rest.UpstreamClient
import com.openbank.customeredge.infrastructure.webauthn.EnrollmentTicketService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.ws.rs.core.Response
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** An interrupted Apple sign-up is resumed by the Apple ID that started it, and by nothing else. */
class OnboardingAppleRecoveryTest {

    private val upstream = mockk<UpstreamClient>()
    private val tickets = mockk<EnrollmentTicketService>()
    private val apple = mockk<AppleSignInStore>(relaxUnitFun = true)
    private val resource = OnboardingResource(upstream, tickets, mockk(relaxed = true)).apply {
        jsonMapper = ObjectMapper()
        partyServiceUrl = "http://party"
        appleSignIn = apple
    }

    private fun body(ticket: String) =
        """{"partyType":"INDIVIDUAL","legalName":"Jana Nováková","email":"j@example.com","linkTicket":$ticket}"""

    @BeforeEach
    fun setUp() {
        every { apple.subjectOf(any()) } returns null
        every { apple.subjectOf("link") } returns "apple-sub"
        every { apple.find("apple-sub") } returns null
        every { apple.unfinishedParty("apple-sub") } returns null
        every { tickets.issue(any()) } answers { "ticket-for-${firstArg<String>()}" }
        every { upstream.postAnonymous(any(), any()) } returns
            Response.status(201).entity("""{"id":"party-1"}""").build()
    }

    @Test
    fun `a first sign-up is remembered and linkTicket is not sent to party-service`() {
        assertThat(resource.startOnboarding(body("\"link\"")).status).isEqualTo(201)
        verify { apple.rememberUnfinishedParty("apple-sub", "party-1") }
        verify {
            upstream.postAnonymous(any(), match { "linkTicket" !in it && "j@example.com" in it && "Nováková" in it })
        }
    }

    @Test
    fun `the same Apple ID gets its unfinished customer back with a fresh ticket`() {
        every { apple.unfinishedParty("apple-sub") } returns "party-1"
        val response = resource.startOnboarding(body("\"link\""))
        assertThat(response.status).isEqualTo(201)
        assertThat(response.entity as String).contains("\"partyId\":\"party-1\"", "ticket-for-party-1")
        verify(exactly = 0) { upstream.postAnonymous(any(), any()) }
    }

    @Test
    fun `an unknown or empty link ticket is 401 and creates nothing`() {
        listOf("\"expired\"", "\"\"").forEach {
            assertThat(resource.startOnboarding(body(it)).status).isEqualTo(401)
        }
        verify(exactly = 0) { upstream.postAnonymous(any(), any()) }
        verify(exactly = 0) { tickets.issue(any()) }
    }

    @Test
    fun `an Apple ID that already has a customer gets 409 and no ticket`() {
        every { apple.find("apple-sub") } returns LinkedCustomer("party-1", "kc-1")
        assertThat(resource.startOnboarding(body("\"link\"")).status).isEqualTo(409)
        verify(exactly = 0) { tickets.issue(any()) }
    }

    @Test
    fun `a taken email is still refused and nothing is remembered`() {
        every { upstream.postAnonymous(any(), any()) } returns Response.status(409).entity("{}").build()
        assertThat(resource.startOnboarding(body("\"link\"")).status).isEqualTo(409)
        verify(exactly = 0) { apple.rememberUnfinishedParty(any(), any()) }
    }

    @Test
    fun `sign-up without a link ticket does not touch Apple state`() {
        assertThat(resource.startOnboarding(body("null")).status).isEqualTo(201)
        verify(exactly = 0) { apple.subjectOf(any()) }
        verify(exactly = 0) { apple.rememberUnfinishedParty(any(), any()) }
    }
}
