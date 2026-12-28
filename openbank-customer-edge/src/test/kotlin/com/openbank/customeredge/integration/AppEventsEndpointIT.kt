// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.customeredge.integration

import io.quarkus.test.common.http.TestHTTPResource
import io.quarkus.test.junit.QuarkusTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

/** The route over real HTTP: it is served, needs no login, and answers with the counts. */
@QuarkusTest
class AppEventsEndpointIT {
    @TestHTTPResource("/customer/v1/app/events")
    lateinit var endpoint: URI

    private fun post(consent: String): HttpResponse<String> = HttpClient.newHttpClient().use { client ->
        val body = """{"analyticsConsent":"$consent","consentVersion":"2026-12","platform":"ios",
            "installId":"11111111-2222-4333-8444-555555555555","appVersion":"0.1.0 (5)",
            "sessionId":"66666666-7777-4888-8999-000000000000","events":[
            {"id":"0193a6f0-0000-4000-8000-000000000001","name":"APP_OPENED","occurredAt":"${Instant.now()}"}]}"""
        client.send(
            HttpRequest.newBuilder(endpoint).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
    }

    @Test
    fun `a batch needs no login`() {
        val response = post("GRANTED")

        assertThat(response.statusCode()).isEqualTo(202)
        assertThat(response.body()).contains("\"accepted\":1", "\"rejected\":0")
    }

    @Test
    fun `a batch without consent is refused`() {
        assertThat(post("DENIED").statusCode()).isEqualTo(403)
    }
}
