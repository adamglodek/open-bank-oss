// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.appevents

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.smallrye.reactive.messaging.kafka.Record
import org.assertj.core.api.Assertions.assertThat
import org.eclipse.microprofile.reactive.messaging.Emitter
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture

class AppEventsResourceTest {
    private val mapper = ObjectMapper()
    private val sent = mutableListOf<Record<String, String>>()
    private val emitter = mockk<Emitter<Record<String, String>>> {
        every { send(capture(sent)) } returns CompletableFuture.completedFuture(null)
    }
    private val resource = AppEventsResource(
        AppEventPublisher(mapper, emitter, SimpleMeterRegistry()),
        mapper,
        Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC),
    )

    private fun event(fields: String, occurredAt: String = "2026-12-28T11:59:00Z") =
        """{"id":"$EVENT_ID","occurredAt":"$occurredAt",$fields}"""

    private fun batch(vararg events: String, consent: String = """"analyticsConsent":"GRANTED",""") =
        """{$consent"consentVersion":"2026-12","installId":"$INSTALL","sessionId":"$SESSION",
            "platform":"ios","appVersion":"0.1.0 (5)","events":[${events.joinToString(",")}]}"""

    private fun counts(body: String): Map<*, *> {
        val response = resource.record(body)
        assertThat(response.status).isEqualTo(202)
        return response.entity as Map<*, *>
    }

    private fun body(index: Int = 0): JsonNode = mapper.readTree(sent[index].value())

    @Test
    fun `an accepted event keeps the app's id and time and is keyed by installation`() {
        val event = event(""""name":"OFFER_LEFT","offer":"TERM_DEPOSIT_6M_CZK_STORY","durationMs":8200""")

        assertThat(counts(batch(event))).isEqualTo(mapOf("accepted" to 1, "rejected" to 0))

        assertThat(sent.single().key()).isEqualTo(INSTALL)
        assertThat(body()["eventId"].asText()).isEqualTo(EVENT_ID)
        assertThat(body()["occurredAt"].asText()).isEqualTo("2026-12-28T11:59:00Z")
        assertThat(body()["payload"]["durationMs"].asLong()).isEqualTo(8200)
        assertThat(body()["payload"]["consentVersion"].asText()).isEqualTo("2026-12")
    }

    @ParameterizedTest
    @ValueSource(strings = ["", """"analyticsConsent":"DENIED",""", """"analyticsConsent":true,"""])
    fun `nothing is sent on without consent`(consent: String) {
        val response = resource.record(batch(event(""""name":"APP_OPENED""""), consent = consent))

        assertThat(response.status).isEqualTo(403)
        assertThat(sent).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """"name":"SOMETHING_ELSE"""",
            """"name":"SCREEN_VIEWED"""",
            """"name":"SCREEN_LEFT","screen":"kyc"""",
            """"name":"SCREEN_LEFT","screen":"kyc","durationMs":3600001""",
            """"name":"SCREEN_LEFT","screen":"kyc","durationMs":-1""",
            """"name":"SCREEN_VIEWED","screen":"jan@example.com"""",
            """"name":"SCREEN_VIEWED","screen":"account_1234567890"""",
            """"name":"ELEMENT_TAPPED","screen":"send","element":"Jan Novak"""",
            """"name":"OFFER_VIEWED","offer":"CZ6508000000192000145399"""",
            """"name":"APP_OPENED","screen":"+420 777 123 456"""",
        ],
    )
    fun `an event that is incomplete or could carry personal data is rejected`(fields: String) {
        assertThat(counts(batch(event(fields)))).isEqualTo(mapOf("accepted" to 0, "rejected" to 1))
        assertThat(sent).isEmpty()
    }

    @Test
    fun `one bad event does not cost the others`() {
        val good = event(""""name":"SCREEN_VIEWED","screen":"kyc"""")

        assertThat(counts(batch(good, event(""""name":"NOPE""""), good)))
            .isEqualTo(mapOf("accepted" to 2, "rejected" to 1))
    }

    @Test
    fun `a week offline is fine, an older event or a clock running ahead is not`() {
        val opened = """"name":"APP_OPENED""""
        val batch = batch(
            event(opened, "2026-12-21T12:00:00Z"),
            event(opened, "2026-12-21T11:59:59Z"),
            event(opened, "2026-12-28T12:05:01Z"),
        )

        assertThat(counts(batch)).isEqualTo(mapOf("accepted" to 1, "rejected" to 2))
    }

    @Test
    fun `a field nobody asked for is not passed on`() {
        counts(batch(event(""""name":"APP_OPENED","email":"jan@example.com"""")))

        assertThat(sent.single().value()).doesNotContain("jan")
    }

    @Test
    fun `malformed batches are refused`() {
        val opened = event(""""name":"APP_OPENED"""")
        val refused = mapOf(
            "not json" to 400,
            "[]" to 400,
            batch() to 400,
            batch(opened).replace(INSTALL, "adam") to 400,
            batch(opened).replace("\"ios\"", "\"toaster\"") to 400,
            batch(*Array(51) { opened }) to 400,
            batch(opened + " ".repeat(33_000)) to 413,
        )

        refused.forEach { (body, status) -> assertThat(resource.record(body).status).isEqualTo(status) }
        assertThat(sent).isEmpty()
    }

    private companion object {
        const val INSTALL = "11111111-2222-4333-8444-555555555555"
        const val SESSION = "66666666-7777-4888-8999-000000000000"
        const val EVENT_ID = "0193a6f0-0000-4000-8000-000000000001"
    }
}
