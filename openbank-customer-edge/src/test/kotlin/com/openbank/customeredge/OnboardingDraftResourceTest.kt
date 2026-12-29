// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge

import com.fasterxml.jackson.databind.ObjectMapper
import com.openbank.customeredge.infrastructure.onboarding.OnboardingDrafts
import com.openbank.customeredge.infrastructure.rest.OnboardingDraftResource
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
import java.util.Optional

class OnboardingDraftResourceTest {

    private val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val url = "http://onboarding/api/v1/onboarding/drafts/$id"
    private val mapper = ObjectMapper()
    private val upstream = mockk<UpstreamClient>()
    private val tickets = mockk<EnrollmentTicketService>()
    private val drafts = OnboardingDrafts(upstream, mapper).apply {
        onboardingServiceUrl = Optional.of("http://onboarding")
    }
    private val resource = OnboardingDraftResource(drafts, mapper)
    private val onboarding = OnboardingResource(upstream, tickets, mockk(relaxed = true)).apply {
        jsonMapper = mapper
        partyServiceUrl = "http://party"
        drafts = this@OnboardingDraftResourceTest.drafts
    }

    private fun status(code: Int, body: String = "") = Response.status(code).entity(body).build()

    @BeforeEach
    fun setUp() {
        every { upstream.put(any(), any(), any()) } returns status(204)
        every { upstream.delete(any(), any()) } returns status(204)
        every { upstream.postAnonymous(any(), any()) } returns status(201, """{"id":"party-1"}""")
        every { tickets.issue(any()) } returns "ticket"
    }

    @Test
    fun `only the known fields are passed on`() {
        val body = """{"step":"EMAIL","noticeVersion":"v1","legalName":"Jana","sessionId":"s","installId":"i"}"""
        assertThat(resource.saveDraft(id, body).status).isEqualTo(204)
        verify {
            upstream.put(url, any(), """{"step":"EMAIL","noticeVersion":"v1","legalName":"Jana","email":null}""")
        }
    }

    @Test
    fun `bad input never reaches onboarding-service`() {
        val good = """{"step":"EMAIL","noticeVersion":"v1"}"""
        assertThat(resource.saveDraft("1-1-1-1-1", good).status).isEqualTo(400)
        assertThat(resource.saveDraft("../records", good).status).isEqualTo(400)
        assertThat(resource.deleteDraft("nope").status).isEqualTo(400)
        listOf("", "[]", "{", """{"step":1}""", """{"legalName":{}}""").forEach {
            assertThat(resource.saveDraft(id, it).status).describedAs(it).isEqualTo(400)
        }
        assertThat(resource.saveDraft(id, " ".repeat(4_097)).status).isEqualTo(413)
        verify(exactly = 0) { upstream.put(any(), any(), any()) }
        verify(exactly = 0) { upstream.delete(any(), any()) }
    }

    @Test
    fun `the app sees 400 and 410, and every other failure as 502 without the inner answer`() {
        mapOf(400 to 400, 410 to 410, 401 to 502, 500 to 502, 200 to 502).forEach { (inner, outer) ->
            every { upstream.put(any(), any(), any()) } returns status(inner, "secret detail")
            val response = resource.saveDraft(id, """{"step":"EMAIL","noticeVersion":"v1"}""")
            assertThat(response.status).describedAs("$inner").isEqualTo(outer)
            assertThat(response.entity.toString()).doesNotContain("secret detail")
        }
    }

    @Test
    fun `registering deletes the draft and does not send its id to party-service`() {
        assertThat(start("\"$id\"").status).isEqualTo(201)
        verify { upstream.postAnonymous(any(), match { "draftId" !in it && "Jana" in it }) }
        verify { upstream.delete(url, any()) }
    }

    @Test
    fun `a draft that cannot be deleted does not fail the registration`() {
        every { upstream.delete(any(), any()) } returns status(502)
        assertThat(start("\"$id\"").status).isEqualTo(201)
    }

    @Test
    fun `a failed registration keeps the draft`() {
        every { upstream.postAnonymous(any(), any()) } returns status(409, "{}")
        assertThat(start("\"$id\"").status).isEqualTo(409)
        verify(exactly = 0) { upstream.delete(any(), any()) }
    }

    @Test
    fun `draftId is optional but must be a UUID`() {
        assertThat(start("null").status).isEqualTo(201)
        assertThat(start("\"nope\"").status).isEqualTo(400)
        verify(exactly = 1) { upstream.postAnonymous(any(), any()) }
        verify(exactly = 0) { upstream.delete(any(), any()) }
    }

    @Test
    fun `without an address nothing is sent, the app gets 503 and registering still works`() {
        listOf(Optional.empty(), Optional.of("")).forEach { address ->
            drafts.onboardingServiceUrl = address
            assertThat(resource.saveDraft(id, """{"step":"EMAIL","noticeVersion":"v1"}""").status).isEqualTo(503)
            assertThat(resource.deleteDraft(id).status).isEqualTo(503)
            assertThat(start("\"$id\"").status).isEqualTo(201)
        }
        verify(exactly = 0) { upstream.put(any(), any(), any()) }
        verify(exactly = 0) { upstream.delete(any(), any()) }
    }

    private fun start(draftId: String) =
        onboarding.startOnboarding("""{"partyType":"INDIVIDUAL","legalName":"Jana","draftId":$draftId}""")
}
