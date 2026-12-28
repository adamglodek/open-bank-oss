// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.appevents

import com.fasterxml.jackson.databind.JsonNode
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** What one batch has in common. [installId] is random, made by the app only after the customer agreed. */
data class AppEventSource(
    val installId: String,
    val sessionId: String,
    val consentVersion: String,
    val platform: String,
    val appVersion: String,
)

data class AppEvent(
    val id: String,
    val name: String,
    val occurredAt: Instant,
    val screen: String?,
    val element: String?,
    val offer: String?,
    val durationMs: Long?,
)

/**
 * Reads the body of `POST /customer/v1/app/events`. The call is anonymous, so nothing is copied
 * through: event names and platforms are closed lists, and screens, elements and offers must have a
 * shape that no name, e-mail address, phone number or account number fits.
 */
object AppEventParser {
    const val CONSENT_GRANTED = "GRANTED"

    val VALID_NAMES = setOf(
        "APP_FIRST_OPENED",
        "APP_OPENED",
        "APP_BACKGROUNDED",
        "SCREEN_VIEWED",
        "SCREEN_LEFT",
        "ELEMENT_TAPPED",
        "OFFER_VIEWED",
        "OFFER_LEFT",
        "OFFER_TAPPED",
        "ONBOARDING_STARTED",
        "ONBOARDING_COMPLETED",
        "KYC_STARTED",
        "KYC_COMPLETED",
    )
    private val NEEDS_SCREEN = setOf("SCREEN_VIEWED", "SCREEN_LEFT", "ELEMENT_TAPPED")
    private val NEEDS_OFFER = setOf("OFFER_VIEWED", "OFFER_LEFT", "OFFER_TAPPED")
    private val NEEDS_DURATION = setOf("SCREEN_LEFT", "OFFER_LEFT")
    private val VALID_PLATFORMS = setOf("ios", "android")

    private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")

    // Letters and underscores only: a digit would let a phone or account number through.
    private val SCREEN_PATTERN = Regex("^[a-z][a-z_]{0,47}$")

    // Offer codes carry a term such as 6M, so digits are allowed, but never four in a row.
    private val OFFER_PATTERN = Regex("^(?!.*[0-9]{4})[A-Z][A-Z0-9_]{0,47}$")
    private val APP_VERSION_PATTERN = Regex("^[0-9]{1,4}(\\.[0-9]{1,4}){0,3}( \\([0-9]{1,6}\\))?$")
    private val CONSENT_VERSION_PATTERN = Regex("^[0-9]{4}-[0-9]{2}(-[0-9]{2})?$")

    /** A phone can be offline for days; anything older is a wrong clock or a replay. */
    private val MAX_AGE: Duration = Duration.parse("P7D")
    private val MAX_CLOCK_SKEW: Duration = Duration.parse("PT5M")
    private val MAX_DURATION_MS = Duration.ofHours(1).toMillis()

    /** Null when the batch header is malformed. */
    fun source(body: JsonNode): AppEventSource? {
        val source = AppEventSource(
            installId = body.uuid("installId") ?: return null,
            sessionId = body.uuid("sessionId") ?: return null,
            consentVersion = body.matching("consentVersion", CONSENT_VERSION_PATTERN) ?: return null,
            platform = body.string("platform") ?: return null,
            appVersion = body.matching("appVersion", APP_VERSION_PATTERN) ?: return null,
        )
        return source.takeIf { it.platform in VALID_PLATFORMS }
    }

    /** Null when the event is not acceptable; the caller counts it as rejected. */
    fun event(node: JsonNode, now: Instant): AppEvent? {
        val event = AppEvent(
            id = node.uuid("id") ?: return null,
            name = node.string("name")?.takeIf { it in VALID_NAMES } ?: return null,
            occurredAt = node.string("occurredAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }
                ?: return null,
            screen = node.matching("screen", SCREEN_PATTERN),
            element = node.matching("element", SCREEN_PATTERN),
            offer = node.matching("offer", OFFER_PATTERN),
            durationMs = node["durationMs"]?.takeIf { it.isIntegralNumber && it.canConvertToLong() }?.longValue(),
        )
        return event.takeIf { it.isComplete(node) && it.isRecent(now) }
    }

    private fun AppEvent.isComplete(node: JsonNode): Boolean {
        val present = mapOf("screen" to screen, "element" to element, "offer" to offer, "durationMs" to durationMs)
        // A field that was sent but did not match its shape rejects the event instead of vanishing.
        val nothingDropped = present.all { (key, value) -> value != null || node[key] == null || node[key].isNull }
        return nothingDropped &&
            (name !in NEEDS_SCREEN || screen != null) &&
            (name != "ELEMENT_TAPPED" || element != null) &&
            (name !in NEEDS_OFFER || offer != null) &&
            (name !in NEEDS_DURATION || durationMs != null) &&
            (durationMs == null || durationMs in 0..MAX_DURATION_MS)
    }

    private fun AppEvent.isRecent(now: Instant) =
        !occurredAt.isBefore(now.minus(MAX_AGE)) && !occurredAt.isAfter(now.plus(MAX_CLOCK_SKEW))

    private fun JsonNode.string(key: String): String? = this[key]?.takeIf { it.isTextual }?.textValue()

    private fun JsonNode.matching(key: String, pattern: Regex) = string(key)?.takeIf(pattern::matches)

    private fun JsonNode.uuid(key: String) = matching(key, UUID_PATTERN)?.let { UUID.fromString(it).toString() }
}
