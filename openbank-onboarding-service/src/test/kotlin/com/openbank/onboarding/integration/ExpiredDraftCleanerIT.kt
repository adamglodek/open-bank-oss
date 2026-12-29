// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.integration

import com.openbank.libs.testing.containers.PostgresTestResource
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import org.assertj.core.api.Assertions.assertThat
import org.eclipse.microprofile.config.ConfigProvider
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant

/** Lets the real cron run: calling the method directly would hide a missing Vert.x context (#2148). */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource::class)
@TestProfile(ExpiredDraftCleanerIT.EverySecond::class)
class ExpiredDraftCleanerIT {

    class EverySecond : QuarkusTestProfile {
        override fun getConfigOverrides() = mapOf(
            "quarkus.scheduler.enabled" to "true",
            "openbank.onboarding.drafts.cleanup-cron" to "* * * * * ?",
        )
    }

    @Test
    fun `the scheduled run deletes expired drafts and keeps recent ones`() {
        connection().use { c ->
            c.createStatement().use { s ->
                s.executeUpdate("DELETE FROM onboarding_drafts")
                s.executeUpdate(insert("Old", "31 days"))
                s.executeUpdate(insert("Recent", "29 days"))
            }
            val deadline = Instant.now().plus(Duration.ofSeconds(20))
            while (names(c).size > 1 && Instant.now() < deadline) Thread.sleep(200)
            assertThat(names(c)).containsExactly("Recent")
        }
    }

    private fun insert(name: String, age: String) =
        "INSERT INTO onboarding_drafts (draft_id, step, notice_version, legal_name, created_at, updated_at) " +
            "VALUES (gen_random_uuid(), 'EMAIL', 'v1', '$name', now(), now() - interval '$age')"

    private fun names(c: Connection): List<String> = c.createStatement().use { s ->
        s.executeQuery("SELECT legal_name FROM onboarding_drafts").use { rs ->
            generateSequence { if (rs.next()) rs.getString(1) else null }.toList()
        }
    }

    private fun connection(): Connection {
        val config = ConfigProvider.getConfig()
        return DriverManager.getConnection(
            config.getValue("quarkus.datasource.jdbc.url", String::class.java),
            config.getValue("quarkus.datasource.username", String::class.java),
            config.getValue("quarkus.datasource.password", String::class.java),
        )
    }
}
