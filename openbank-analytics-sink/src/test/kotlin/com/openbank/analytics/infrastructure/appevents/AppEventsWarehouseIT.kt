// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.infrastructure.appevents

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.openbank.analytics.application.appevents.AppEventRow
import com.openbank.analytics.infrastructure.support.KGenericContainer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** V19 on a real ClickHouse, filled with the rows [ClickHouseAppEventSink] writes. */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppEventsWarehouseIT {

    companion object {
        @Container
        @JvmStatic
        private val clickhouse: KGenericContainer =
            KGenericContainer(System.getenv("OB_IT_CLICKHOUSE_IMAGE") ?: "clickhouse/clickhouse-server:26.8-alpine")
                .withEnv("CLICKHOUSE_SKIP_USER_SETUP", "1")
                .withExposedPorts(8123)
                .waitingFor(Wait.forHttp("/ping").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(5)))
    }

    private val http = HttpClient.newHttpClient()
    private val day = Instant.now().minus(Duration.ofDays(1))
    private val sink = ClickHouseAppEventSink().apply { mapper = jacksonObjectMapper() }

    private fun q(sql: String): String {
        val request = HttpRequest.newBuilder(URI.create("http://${clickhouse.host}:${clickhouse.getMappedPort(8123)}/"))
            .POST(HttpRequest.BodyPublishers.ofString(sql)).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) { "ClickHouse ${response.statusCode()}: ${response.body().take(400)}" }
        return response.body().trim()
    }

    private fun row(install: Int, name: String, offer: String = "", durationMs: Long? = null) = AppEventRow(
        eventId = UUID.randomUUID(),
        installId = UUID(0, install.toLong()),
        sessionId = UUID(1, install.toLong()),
        occurredAt = day,
        ingestedAt = Instant.now(),
        name = name,
        screen = "",
        element = "",
        offer = offer,
        durationMs = durationMs,
        platform = "ios",
        appVersion = "0.1.0 (5)",
        consentVersion = "2026-12",
        synthetic = false,
    )

    private fun insert(vararg rows: AppEventRow) = rows.forEach {
        q("INSERT INTO openbank_analytics.silver_app_events FORMAT JSONEachRow\n${sink.insertBody(it)}")
    }

    @BeforeAll
    fun schemaAndRows() {
        val dir = Path.of("src/main/resources/clickhouse")
        val statements = listOf("V1__analytics_bronze_silver.sql", "V19__app_events.sql", "V19__app_events.sql")
        statements.forEach { file ->
            Files.readString(dir.resolve(file)).replace(Regex("--[^\n]*"), "")
                .split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach(::q)
        }
        val left = row(1, "OFFER_LEFT", offer = "REWARDS_STORY", durationMs = 8_000)
        insert(row(1, "APP_FIRST_OPENED"), row(1, "OFFER_VIEWED", offer = "REWARDS_STORY"), left)
        // The app sent the batch again: same event id, later arrival.
        insert(left.copy(ingestedAt = Instant.now().plusSeconds(5)))
        insert(row(2, "APP_FIRST_OPENED"), row(2, "ONBOARDING_STARTED"), row(2, "KYC_STARTED"))
        insert(row(3, "KYC_COMPLETED").copy(synthetic = true))
    }

    @Test
    fun `an event sent twice counts once`() {
        assertThat(
            q("SELECT count(), sum(duration_ms) FROM openbank_analytics.gold_app_events WHERE name = 'OFFER_LEFT'"),
        ).isEqualTo("1\t8000")
    }

    @Test
    fun `milestones count installations and leave synthetic ones out`() {
        val answer = q(
            "SELECT count(), sum(offer_viewed), sum(onboarding_started), sum(kyc_started), sum(kyc_completed) " +
                "FROM openbank_analytics.gold_app_install_milestones",
        )

        assertThat(answer).isEqualTo("2\t1\t1\t1\t0")
    }

    @Test
    fun `rows expire after 13 months and never reach bronze`() {
        assertThat(q("SHOW CREATE TABLE openbank_analytics.silver_app_events")).contains("toIntervalMonth(13)")
        assertThat(q("SELECT count() FROM openbank_analytics.bronze_events")).isEqualTo("0")
    }
}
