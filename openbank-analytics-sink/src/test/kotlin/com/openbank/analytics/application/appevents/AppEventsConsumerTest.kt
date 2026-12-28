// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.application.appevents

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.openbank.analytics.application.port.out.AppEventSink
import com.openbank.analytics.application.port.out.DeadLetterRecord
import com.openbank.analytics.application.port.out.DeadLetterSink
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.eclipse.microprofile.reactive.messaging.Message
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Clock
import java.util.concurrent.CompletableFuture

class AppEventsConsumerTest {
    private val rows = mutableListOf<AppEventRow>()
    private val quarantined = mutableListOf<DeadLetterRecord>()
    private var warehouseUp = true
    private var acked = false
    private var nacked = false

    private val consumer = AppEventsConsumer().apply {
        sink = object : AppEventSink {
            override suspend fun write(row: AppEventRow) {
                if (!warehouseUp) throw IOException("clickhouse unavailable")
                rows += row
            }
        }
        deadLetters = object : DeadLetterSink {
            override suspend fun quarantine(record: DeadLetterRecord) {
                quarantined += record
            }
        }
        objectMapper = jacksonObjectMapper()
        clock = Clock.systemUTC()
    }

    private fun consume(payload: String): Unit = runBlocking {
        consumer.consume(
            Message.of(
                payload,
                {
                    acked = true
                    CompletableFuture.completedFuture(null)
                },
                { _: Throwable ->
                    nacked = true
                    CompletableFuture.completedFuture(null)
                },
            ),
        )
    }

    private val event = """{"eventId":"0193a6f0-0000-4000-8000-000000000001","eventType":"app.interaction",
        "aggregateType":"APP_INSTALL","aggregateId":"11111111-2222-4333-8444-555555555555",
        "sourceService":"customer-edge","schemaVersion":1,"occurredAt":"2026-12-28T11:59:00Z",
        "payload":{"installId":"11111111-2222-4333-8444-555555555555",
        "sessionId":"66666666-7777-4888-8999-000000000000","consentVersion":"2026-12","platform":"ios",
        "appVersion":"0.1.0 (5)","name":"SCREEN_LEFT","screen":"kyc","durationMs":4200}}"""

    @Test
    fun `an app event becomes one row and is acked`() {
        consume(event)

        val row = rows.single()
        assertThat(row.name).isEqualTo("SCREEN_LEFT")
        assertThat(row.screen).isEqualTo("kyc")
        assertThat(row.offer).isEmpty()
        assertThat(row.durationMs).isEqualTo(4200)
        assertThat(acked).isTrue()
    }

    @Test
    fun `a record without a consent version is quarantined without its content`() {
        consume(event.replace(""""consentVersion":"2026-12",""", ""))

        assertThat(rows).isEmpty()
        assertThat(quarantined.single().rawPayload).doesNotContain("11111111")
        assertThat(acked).isTrue()
    }

    @Test
    fun `a warehouse that is down nacks instead of losing the event`() {
        warehouseUp = false

        consume(event)

        assertThat(nacked).isTrue()
        assertThat(acked).isFalse()
        assertThat(quarantined).isEmpty()
    }
}
