// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.apple

import io.quarkus.logging.Log
import jakarta.enterprise.context.ApplicationScoped
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jose4j.http.Get
import org.jose4j.jwa.AlgorithmConstraints
import org.jose4j.jwa.AlgorithmConstraints.ConstraintType
import org.jose4j.jwk.HttpsJwks
import org.jose4j.jws.AlgorithmIdentifiers
import org.jose4j.jwt.consumer.InvalidJwtException
import org.jose4j.jwt.consumer.JwtConsumer
import org.jose4j.jwt.consumer.JwtConsumerBuilder
import org.jose4j.keys.resolvers.HttpsJwksVerificationKeyResolver
import org.jose4j.keys.resolvers.VerificationKeyResolver
import java.io.IOException
import java.util.Optional

/** What a verified Apple identity token proves. [subject] is Apple's stable id for the person. */
data class AppleIdentity(val subject: String, val nonce: String)

sealed interface AppleTokenResult {
    data class Verified(val identity: AppleIdentity) : AppleTokenResult
    data object Rejected : AppleTokenResult

    /** Apple's signing keys could not be fetched, so the token was neither accepted nor refused. */
    data object KeysUnavailable : AppleTokenResult
}

/**
 * Verifies the identity token an iOS app receives from Sign in with Apple: RS256 signature against
 * Apple's published keys, issuer, audience, expiry, and the presence of a subject and a nonce.
 *
 * The audience is the app's bundle id. Without it any app's Apple token would be accepted here, so
 * an unset audience switches the feature off ([enabled]) instead of skipping that check.
 */
@ApplicationScoped
class AppleIdentityTokenVerifier {

    @ConfigProperty(name = "openbank.apple.audience")
    var audience: Optional<String> = Optional.empty()

    @ConfigProperty(name = "openbank.apple.issuer", defaultValue = "https://appleid.apple.com")
    var issuer: String = "https://appleid.apple.com"

    @ConfigProperty(name = "openbank.apple.jwks-url", defaultValue = "https://appleid.apple.com/auth/keys")
    var jwksUrl: String = "https://appleid.apple.com/auth/keys"

    /** Replaced in unit tests; otherwise Apple's key set, cached by jose4j. */
    internal var keyResolver: VerificationKeyResolver? = null

    private val consumer: JwtConsumer by lazy {
        JwtConsumerBuilder()
            .setJwsAlgorithmConstraints(
                AlgorithmConstraints(ConstraintType.PERMIT, AlgorithmIdentifiers.RSA_USING_SHA256),
            )
            .setVerificationKeyResolver(keyResolver ?: appleKeys())
            .setExpectedIssuer(true, issuer)
            .setExpectedAudience(true, audience.get())
            .setRequireExpirationTime()
            .setRequireSubject()
            .setAllowedClockSkewInSeconds(CLOCK_SKEW_SECONDS)
            .build()
    }

    fun enabled(): Boolean = audience.filter { it.isNotBlank() }.isPresent

    fun verify(identityToken: String): AppleTokenResult {
        if (!enabled()) return AppleTokenResult.Rejected
        val claims = try {
            consumer.processToClaims(identityToken)
        } catch (e: InvalidJwtException) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is IOException }) {
                Log.warnf("Apple signing keys unavailable: %s", e.cause?.message)
                return AppleTokenResult.KeysUnavailable
            }
            // The exception text can quote the token's claims, so log the reasons as codes only.
            Log.warnf("Apple identity token rejected, codes=%s", e.errorDetails.map { it.errorCode })
            return AppleTokenResult.Rejected
        }
        val nonce = claims.getClaimValueAsString("nonce")?.takeIf { it.isNotBlank() }
            ?: return AppleTokenResult.Rejected
        return AppleTokenResult.Verified(AppleIdentity(claims.subject, nonce))
    }

    private fun appleKeys(): VerificationKeyResolver {
        val jwks = HttpsJwks(jwksUrl)
        jwks.setSimpleHttpGet(
            Get().apply {
                setConnectTimeout(HTTP_TIMEOUT_MILLIS)
                setReadTimeout(HTTP_TIMEOUT_MILLIS)
            },
        )
        // An unknown key id triggers a refetch. This route is anonymous, so bound how often.
        jwks.setRefreshReprieveThreshold(REFETCH_INTERVAL_MILLIS)
        return HttpsJwksVerificationKeyResolver(jwks)
    }

    private companion object {
        const val CLOCK_SKEW_SECONDS = 60
        const val HTTP_TIMEOUT_MILLIS = 5_000
        const val REFETCH_INTERVAL_MILLIS = 60_000L
    }
}
