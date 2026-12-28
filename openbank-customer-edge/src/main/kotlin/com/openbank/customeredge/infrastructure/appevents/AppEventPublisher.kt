// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.appevents

import com.fasterxml.jackson.databind.ObjectMapper
import io.micrometer.core.instrument.MeterRegistry
import io.quarkus.logging.Log
import io.smallrye.reactive.messaging.kafka.Record
import jakarta.enterprise.context.ApplicationScoped
import org.eclipse.microprofile.reactive.messaging.Channel
import org.eclipse.microprofile.reactive.messaging.Emitter
import org.eclipse.microprofile.reactive.messaging.OnOverflow

/**
 * App usage events, sent only for customers who agreed to analytics.
 *
 * A topic of its own because the sink keeps these rows for 13 months in `silver_app_events`. The
 * other telemetry streams land in bronze, which is kept for at least 10 years: right for a record,
 * far too long for what somebody tapped.
 *
 * Best-effort like the other telemetry: a Kafka outage is an ERROR log, never a failed request.
 */
@ApplicationScoped
class AppEventPublisher(
    private val objectMapper: ObjectMapper,
    @Channel("app-events-out")
    @OnOverflow(value = OnOverflow.Strategy.BUFFER, bufferSize = BUFFER_SIZE)
    private val emitter: Emitter<Record<String, String>>,
    private val meterRegistry: MeterRegistry,
) {

    @Suppress("TooGenericExceptionCaught") // telemetry must never break the app
    fun emit(source: AppEventSource, event: AppEvent) {
        try {
            meterRegistry.counter("openbank.app.interaction.events", "name", event.name).increment()
            val payload = objectMapper.createObjectNode()
            payload.put("installId", source.installId)
            payload.put("sessionId", source.sessionId)
            payload.put("consentVersion", source.consentVersion)
            payload.put("platform", source.platform)
            payload.put("appVersion", source.appVersion)
            payload.put("name", event.name)
            event.screen?.let { payload.put("screen", it) }
            event.element?.let { payload.put("element", it) }
            event.offer?.let { payload.put("offer", it) }
            event.durationMs?.let { payload.put("durationMs", it) }

            // A local, because the event-contract gate looks for the literal.
            val eventType = "app.interaction"
            val node = objectMapper.createObjectNode()
            // The app's id, not a new one: a batch the app sends again must not count twice.
            node.put("eventId", event.id)
            node.put("eventType", eventType)
            node.put("aggregateType", AGGREGATE_TYPE)
            node.put("aggregateId", source.installId)
            node.put("sourceService", "customer-edge")
            node.put("schemaVersion", 1)
            node.put("occurredAt", event.occurredAt.toString())
            node.replace("payload", payload)

            emitter.send(Record.of(source.installId, objectMapper.writeValueAsString(node)))
                .whenComplete { _, err ->
                    if (err != null) Log.error("app event emit failed for ${event.name}: ${err.message}")
                }
        } catch (e: Exception) {
            Log.error("app event emit failed for ${event.name}: ${e.message}", e)
        }
    }

    companion object {
        const val AGGREGATE_TYPE = "APP_INSTALL"
    }
}

/** About twenty full batches while the broker is slow. */
private const val BUFFER_SIZE = 1024L
