// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.infrastructure.apple

import org.assertj.core.api.Assertions.assertThat
import org.jose4j.jwk.RsaJsonWebKey
import org.jose4j.jwk.RsaJwkGenerator
import org.jose4j.jws.AlgorithmIdentifiers
import org.jose4j.jws.JsonWebSignature
import org.jose4j.jwt.JwtClaims
import org.jose4j.keys.HmacKey
import org.jose4j.keys.resolvers.JwksVerificationKeyResolver
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.util.Optional

/** Signs real tokens with a local key standing in for Apple's, one defect per test. */
class AppleIdentityTokenVerifierTest {

    private val appleKey = RsaJwkGenerator.generateJwk(2048).apply { keyId = "apple-1" }

    private val verifier = AppleIdentityTokenVerifier().apply {
        audience = Optional.of(BUNDLE_ID)
        keyResolver = JwksVerificationKeyResolver(listOf(appleKey))
    }

    private fun claims() = JwtClaims().apply {
        issuer = "https://appleid.apple.com"
        setAudience(BUNDLE_ID)
        subject = "001234.abc"
        setIssuedAtToNow()
        setExpirationTimeMinutesInTheFuture(10f)
        setStringClaim("nonce", "nonce-1")
    }

    private fun sign(claims: JwtClaims, key: RsaJsonWebKey = appleKey) = JsonWebSignature().apply {
        payload = claims.toJson()
        this.key = key.privateKey
        keyIdHeaderValue = "apple-1"
        algorithmHeaderValue = AlgorithmIdentifiers.RSA_USING_SHA256
    }.compactSerialization

    // Returns Unit on purpose: JUnit ignores a test function that returns a value.
    private fun assertRejected(token: String) {
        assertThat(verifier.verify(token)).isEqualTo(AppleTokenResult.Rejected)
    }

    @Test
    fun `a genuine token yields the subject and nonce`() {
        assertThat(verifier.verify(sign(claims())))
            .isEqualTo(AppleTokenResult.Verified(AppleIdentity("001234.abc", "nonce-1")))
    }

    @Test
    fun `a token signed by another key under Apple's key id is rejected`() {
        assertRejected(sign(claims(), RsaJwkGenerator.generateJwk(2048)))
    }

    @Test
    fun `a token for another app is rejected`() = assertRejected(sign(claims().apply { setAudience("com.other.app") }))

    @Test
    fun `a token without an audience is rejected`() = assertRejected(sign(claims().apply { unsetClaim("aud") }))

    @Test
    fun `a token from another issuer is rejected`() =
        assertRejected(sign(claims().apply { issuer = "https://accounts.example.com" }))

    @Test
    fun `an expired token is rejected`() =
        assertRejected(sign(claims().apply { setExpirationTimeMinutesInTheFuture(-5f) }))

    @Test
    fun `a token without an expiry is rejected`() = assertRejected(sign(claims().apply { unsetClaim("exp") }))

    @Test
    fun `a token without a subject is rejected`() = assertRejected(sign(claims().apply { unsetClaim("sub") }))

    @Test
    fun `a token without a nonce is rejected`() = assertRejected(sign(claims().apply { unsetClaim("nonce") }))

    @Test
    fun `an unsigned token is rejected`() = assertRejected(
        JsonWebSignature().apply {
            payload = claims().toJson()
            setAlgorithmConstraints(org.jose4j.jwa.AlgorithmConstraints.NO_CONSTRAINTS)
            algorithmHeaderValue = AlgorithmIdentifiers.NONE
        }.compactSerialization,
    )

    @Test
    fun `an HMAC token keyed with the public key is rejected`() = assertRejected(
        JsonWebSignature().apply {
            payload = claims().toJson()
            keyIdHeaderValue = "apple-1"
            key = HmacKey(appleKey.publicKey.encoded)
            algorithmHeaderValue = AlgorithmIdentifiers.HMAC_SHA256
        }.compactSerialization,
    )

    @Test
    fun `text that is not a token is rejected`() = assertRejected("not-a-token")

    @Test
    fun `an unset or blank audience disables the feature`() {
        listOf(Optional.empty(), Optional.of(" ")).forEach { unset ->
            val off = AppleIdentityTokenVerifier().apply {
                audience = unset
                keyResolver = JwksVerificationKeyResolver(listOf(appleKey))
            }
            assertThat(off.enabled()).isFalse()
            assertThat(off.verify(sign(claims()))).isEqualTo(AppleTokenResult.Rejected)
        }
    }

    @Test
    fun `unreachable signing keys are reported apart from a bad token`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val offline = AppleIdentityTokenVerifier().apply {
            audience = Optional.of(BUNDLE_ID)
            jwksUrl = "http://127.0.0.1:$closedPort/keys"
        }
        assertThat(offline.verify(sign(claims()))).isEqualTo(AppleTokenResult.KeysUnavailable)
    }

    private companion object {
        const val BUNDLE_ID = "com.example.demo"
    }
}
