// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.integration

import com.openbank.analytics.application.appevents.AppEventRow
import com.openbank.analytics.application.port.out.AppEventSink
import com.openbank.analytics.it.RedpandaTestResource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Alternative
import jakarta.inject.Inject
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Real Kafka -> `app-events-in` as application.yaml declares it. The profile sets neither `group.id`
 * nor `auto.offset.reset`, so this fails if the connector does not read the nested keys.
 */
@Tag("integration")
@QuarkusTest
@TestProfile(AppEventsChannelIT.Profile::class)
class AppEventsChannelIT {

    class Profile : QuarkusTestProfile {
        override fun testResources() = listOf(QuarkusTestProfile.TestResourceEntry(RedpandaTestResource::class.java))

        override fun getConfigOverrides(): Map<String, String> = mapOf(
            "mp.messaging.incoming.analytics-events-in.enabled" to "false",
            "quarkus.http.test-port" to "0",
        )

        override fun getEnabledAlternatives(): Set<Class<*>> = setOf(CapturingSink::class.java)
    }

    /** No @Priority: selected only by [Profile.getEnabledAlternatives]. */
    @Alternative
    @ApplicationScoped
    class CapturingSink : AppEventSink {
        val rows = LinkedBlockingQueue<AppEventRow>()

        override suspend fun write(row: AppEventRow) {
            rows += row
        }
    }

    @Inject lateinit var sink: CapturingSink

    @Test
    fun `an app event reaches the sink through its own consumer group`() {
        val connection = mapOf("bootstrap.servers" to checkNotNull(RedpandaTestResource.lastBootstrapServers))
        val serializer = "org.apache.kafka.common.serialization.StringSerializer"
        KafkaProducer<String, String>(
            connection + mapOf("key.serializer" to serializer, "value.serializer" to serializer),
        ).use { it.send(ProducerRecord("openbank.app.interaction.events", INSTALL, EVENT)).get(15, TimeUnit.SECONDS) }

        val row = checkNotNull(sink.rows.poll(45, TimeUnit.SECONDS)) { "no app event arrived" }

        assertThat(row.installId.toString()).isEqualTo(INSTALL)
        assertThat(row.name).isEqualTo("APP_OPENED")
        AdminClient.create(connection).use { admin ->
            assertThat(admin.listGroups().all().get(10, TimeUnit.SECONDS).map { it.groupId() })
                .contains("analytics-sink-app")
        }
    }

    private companion object {
        const val INSTALL = "11111111-2222-4333-8444-555555555555"
        const val EVENT = """{"eventId":"0193a6f0-0000-4000-8000-000000000001","eventType":"app.interaction",
            "occurredAt":"2026-12-28T11:59:00Z","payload":{"installId":"$INSTALL",
            "sessionId":"66666666-7777-4888-8999-000000000000","consentVersion":"2026-12","platform":"ios",
            "appVersion":"0.1.0 (5)","name":"APP_OPENED"}}"""
    }
}
