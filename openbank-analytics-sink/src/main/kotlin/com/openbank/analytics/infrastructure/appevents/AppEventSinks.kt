// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.infrastructure.appevents

import com.fasterxml.jackson.databind.ObjectMapper
import com.openbank.analytics.application.appevents.AppEventRow
import com.openbank.analytics.application.port.out.AppEventSink
import com.openbank.analytics.infrastructure.clickhouse.ClickHouseClient
import com.openbank.analytics.infrastructure.mcp.CLICKHOUSE_ALTERNATIVE_PRIORITY
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.annotation.Priority
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Alternative
import jakarta.inject.Inject
import org.jboss.logging.Logger
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Default (offline) [AppEventSink]: drops the row and says so. */
@ApplicationScoped
class LoggingAppEventSink : AppEventSink {
    private val log = Logger.getLogger(LoggingAppEventSink::class.java)

    override suspend fun write(row: AppEventRow) {
        log.debugf("app event dropped, no warehouse in this build: %s", row.name)
    }
}

/** `silver_app_events` in ClickHouse (V19). */
@ApplicationScoped
@Alternative
@Priority(CLICKHOUSE_ALTERNATIVE_PRIORITY)
@IfBuildProperty(name = "openbank.analytics.sink.type", stringValue = "clickhouse")
open class ClickHouseAppEventSink : AppEventSink {
    @Inject lateinit var client: ClickHouseClient

    @Inject lateinit var mapper: ObjectMapper

    override suspend fun write(row: AppEventRow) {
        client.insert("silver_app_events", insertBody(row))
    }

    /** Pure: the JSONEachRow body, keyed by V19's column names. */
    internal fun insertBody(row: AppEventRow): String = mapper.writeValueAsString(
        linkedMapOf(
            "event_id" to row.eventId.toString(),
            "install_id" to row.installId.toString(),
            "session_id" to row.sessionId.toString(),
            "occurred_at" to TIMESTAMP.format(row.occurredAt),
            "ingested_at" to TIMESTAMP.format(row.ingestedAt),
            "name" to row.name,
            "screen" to row.screen,
            "element" to row.element,
            "offer" to row.offer,
            "duration_ms" to row.durationMs,
            "platform" to row.platform,
            "app_version" to row.appVersion,
            "consent_version" to row.consentVersion,
            "synthetic" to if (row.synthetic) 1 else 0,
        ),
    )

    private companion object {
        val TIMESTAMP: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC)
    }
}
