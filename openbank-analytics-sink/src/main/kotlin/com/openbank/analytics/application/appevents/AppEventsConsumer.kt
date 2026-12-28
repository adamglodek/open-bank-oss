// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.application.appevents

import com.fasterxml.jackson.databind.ObjectMapper
import com.openbank.analytics.application.EventAddress
import com.openbank.analytics.application.port.out.AppEventSink
import com.openbank.analytics.application.port.out.DeadLetterRecord
import com.openbank.analytics.application.port.out.DeadLetterSink
import com.openbank.libs.messaging.EventRetry
import io.smallrye.mutiny.Uni
import io.smallrye.mutiny.coroutines.awaitSuspending
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Inject
import org.eclipse.microprofile.reactive.messaging.Incoming
import org.eclipse.microprofile.reactive.messaging.Message
import org.jboss.logging.Logger
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant

/**
 * App usage events, from customers who agreed to analytics.
 *
 * On a channel of its own, because `analytics-events-in` writes everything it reads to bronze, and
 * bronze is kept for at least 10 years. These rows go to `silver_app_events` only.
 *
 * Failures are settled as in [com.openbank.analytics.application.AnalyticsConsumer]: a record that
 * cannot be read is quarantined and ACKed, a failed write is NACKed.
 */
@ApplicationScoped
class AppEventsConsumer {

    @Inject lateinit var sink: AppEventSink

    @Inject lateinit var deadLetters: DeadLetterSink

    @Inject lateinit var objectMapper: ObjectMapper

    @Inject lateinit var clock: Clock

    private val log = Logger.getLogger(AppEventsConsumer::class.java)

    @Incoming("app-events-in")
    @Suppress("TooGenericExceptionCaught") // the two catches have opposite outcomes
    suspend fun consume(message: Message<String>) {
        val now = Instant.now(clock)
        val row = try {
            AppEventRow.of(objectMapper.readTree(message.payload), EventAddress.of(message).synthetic, now)
        } catch (e: Exception) {
            // The class only: a parser's message can quote the record.
            val why = "unreadable app event: ${e.javaClass.simpleName}"
            log.error(why)
            val hash = sha256(message.payload)
            deadLetters.quarantine(DeadLetterRecord(hash, "<withheld: app event sha256=$hash>", why, now))
            return settle(message)
        }
        try {
            EventRetry.withRetry(log, "app event write", row.eventId) { sink.write(row) }
        } catch (e: Exception) {
            log.errorf("App event write failed after retries, nacking: %s", e.javaClass.simpleName)
            return settle(message, e)
        }
        settle(message)
    }

    private suspend fun settle(message: Message<String>, cause: Throwable? = null) {
        val stage = if (cause == null) message.ack() else message.nack(cause)
        Uni.createFrom().completionStage(stage).awaitSuspending()
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
