// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.apple

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.quarkus.redis.datasource.RedisDataSource
import io.quarkus.redis.datasource.value.SetArgs
import jakarta.enterprise.context.ApplicationScoped
import java.security.SecureRandom
import java.util.Base64

/** The customer an Apple ID signs in as. */
data class LinkedCustomer(val partyId: String, val keycloakUserId: String)

/**
 * Redis-backed state for Sign in with Apple: single-use nonces, short-lived link tickets, and the
 * durable link from an Apple subject to a customer (no TTL, like a stored passkey).
 */
@ApplicationScoped
class AppleSignInStore(redis: RedisDataSource, private val objectMapper: ObjectMapper) {
    private val values = redis.value(String::class.java)
    private val keys = redis.key()
    private val random = SecureRandom()

    fun issueNonce(): String = randomId().also { values.set(NONCE_KEY + it, "1", SetArgs().ex(NONCE_TTL_SECONDS)) }

    /** True once per issued nonce, which makes a captured identity token worthless after its use. */
    fun consumeNonce(nonce: String): Boolean = values.getdel(NONCE_KEY + nonce) != null

    /** Remembers a verified Apple subject while its owner fills in the onboarding form. */
    fun issueLinkTicket(subject: String): String =
        randomId().also { values.set(TICKET_KEY + it, subject, SetArgs().ex(LINK_TICKET_TTL_SECONDS)) }

    fun subjectOf(linkTicket: String): String? = values.get(TICKET_KEY + linkTicket)

    fun discardLinkTicket(linkTicket: String) {
        keys.del(TICKET_KEY + linkTicket)
    }

    fun find(subject: String): LinkedCustomer? = values.get(SUBJECT_KEY + subject)?.let { objectMapper.readValue(it) }

    /** The customer this Apple ID registered but has not linked yet, if sign-up was interrupted. */
    fun unfinishedParty(subject: String): String? = values.get(UNFINISHED_KEY + subject)

    fun rememberUnfinishedParty(subject: String, partyId: String) {
        values.setnx(UNFINISHED_KEY + subject, partyId)
    }

    /** Links [subject] unless it is linked already, and returns the customer it is linked to. */
    fun linkIfAbsent(subject: String, customer: LinkedCustomer): LinkedCustomer {
        val created = values.setnx(SUBJECT_KEY + subject, objectMapper.writeValueAsString(customer))
        val linked = if (created) customer else checkNotNull(find(subject)) { "Apple link disappeared while linking" }
        keys.del(UNFINISHED_KEY + subject)
        return linked
    }

    private fun randomId(): String = ByteArray(ID_BYTES).also { random.nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private companion object {
        const val NONCE_KEY = "edge:apple:nonce:"
        const val TICKET_KEY = "edge:apple:link:"
        const val SUBJECT_KEY = "edge:apple:sub:"
        const val UNFINISHED_KEY = "edge:apple:unfinished:"
        const val ID_BYTES = 32

        // The Apple sheet can include a password and a two-factor code.
        const val NONCE_TTL_SECONDS = 10L * 60

        // Covers filling in the onboarding form between the Apple sheet and the link call.
        const val LINK_TICKET_TTL_SECONDS = 30L * 60
    }
}
