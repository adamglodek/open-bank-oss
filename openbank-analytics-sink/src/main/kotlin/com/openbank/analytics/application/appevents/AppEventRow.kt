// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.application.appevents

import com.fasterxml.jackson.databind.JsonNode
import java.time.Instant
import java.util.UUID

/** One row of `silver_app_events`. It has no field for a customer, an address or free text. */
data class AppEventRow(
    val eventId: UUID,
    val installId: UUID,
    val sessionId: UUID,
    val occurredAt: Instant,
    val ingestedAt: Instant,
    val name: String,
    val screen: String,
    val element: String,
    val offer: String,
    val durationMs: Long?,
    val platform: String,
    val appVersion: String,
    val consentVersion: String,
    val synthetic: Boolean,
) {
    companion object {
        // The vocabulary belongs to customer-edge. Here only the shape is held, so that a new event
        // name does not need a release of this service.
        private val TOKEN = Regex("^[A-Za-z0-9][A-Za-z0-9_.() -]{0,63}$")

        /** Throws on a record that customer-edge cannot have sent. Unknown fields are not copied. */
        fun of(node: JsonNode, synthetic: Boolean, now: Instant): AppEventRow {
            val payload = requireNotNull(node["payload"]) { "no payload" }
            return AppEventRow(
                eventId = UUID.fromString(node.text("eventId")),
                installId = UUID.fromString(payload.text("installId")),
                sessionId = UUID.fromString(payload.text("sessionId")),
                occurredAt = Instant.parse(node.text("occurredAt")),
                ingestedAt = now,
                name = payload.token("name"),
                screen = payload.optionalToken("screen"),
                element = payload.optionalToken("element"),
                offer = payload.optionalToken("offer"),
                durationMs = payload["durationMs"]?.takeIf { it.isIntegralNumber }?.longValue()
                    ?.also { require(it >= 0) { "negative durationMs" } },
                platform = payload.token("platform"),
                appVersion = payload.token("appVersion"),
                // Without it there is no proof that the customer agreed, so there is no row.
                consentVersion = payload.token("consentVersion"),
                synthetic = synthetic,
            )
        }

        private fun JsonNode.text(key: String): String =
            requireNotNull(this[key]?.takeIf { it.isTextual }?.textValue()) { "$key is missing" }

        private fun JsonNode.token(key: String): String =
            text(key).also { require(TOKEN.matches(it)) { "$key has an unexpected shape" } }

        private fun JsonNode.optionalToken(key: String): String = if (hasNonNull(key)) token(key) else ""
    }
}
