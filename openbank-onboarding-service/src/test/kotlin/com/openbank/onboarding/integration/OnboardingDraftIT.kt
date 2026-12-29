// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.integration

import com.openbank.libs.security.Roles
import com.openbank.libs.testing.containers.PostgresTestResource
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.security.TestSecurity
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import io.restassured.path.json.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.eclipse.microprofile.config.ConfigProvider
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID

/** Over real HTTP and a real database, because the guarantees live in the SQL. */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource::class)
@TestSecurity(user = "operator", roles = [Roles.OPERATOR])
class OnboardingDraftIT {

    private val id = UUID.randomUUID()

    @BeforeEach
    fun empty() {
        sql("DELETE FROM onboarding_drafts")
    }

    @Test
    fun `a draft shows the step and whatever was entered so far`() {
        val before = Instant.now().minusSeconds(1)
        assertThat(put("""{"step":"WELCOME","noticeVersion":"v1"}""")).isEqualTo(204)
        assertThat(list().getString("items[0].legalName")).isNull()

        assertThat(put("""{"step":"EMAIL","noticeVersion":"v1","legalName":" Jana Nováková "}""")).isEqualTo(204)

        val page = list()
        assertThat(page.getInt("total")).isEqualTo(1)
        assertThat(page.getString("items[0].legalName")).isEqualTo("Jana Nováková")
        assertThat(page.getString("items[0].email")).isNull()
        assertThat(page.getString("items[0].step")).isEqualTo("EMAIL")
        assertThat(page.getInt("items[0].stepNumber")).isEqualTo(3)
        assertThat(page.getInt("items[0].stepCount")).isEqualTo(5)
        assertThat(Instant.parse(page.getString("items[0].updatedAt"))).isBetween(before, Instant.now().plusSeconds(1))
        assertThat(page.getMap<String, Any>("items[0]")).doesNotContainKey("draftId")
    }

    @Test
    fun `the latest change comes first`() {
        put("""{"step":"EMAIL","noticeVersion":"v1","legalName":"First"}""")
        put("""{"step":"EMAIL","noticeVersion":"v1","legalName":"Second"}""", UUID.randomUUID())
        put("""{"step":"AGREEMENT","noticeVersion":"v1","legalName":"First"}""")
        assertThat(list().getList<String>("items.legalName")).containsExactly("First", "Second")
    }

    @Test
    fun `a closed draft is erased and a late save cannot bring it back`() {
        put("""{"step":"EMAIL","noticeVersion":"v1","legalName":"Jana","email":"j@example.com"}""")
        assertThat(delete()).isEqualTo(204)
        assertThat(delete()).isEqualTo(204)
        assertThat(put("""{"step":"EMAIL","noticeVersion":"v1","legalName":"Jana"}""")).isEqualTo(410)
        assertThat(list().getInt("total")).isZero()
        assertThat(count("legal_name IS NOT NULL OR email IS NOT NULL")).isZero()
    }

    @Test
    fun `a delete that overtakes the save wins`() {
        assertThat(delete()).isEqualTo(204)
        assertThat(put("""{"step":"WELCOME","noticeVersion":"v1"}""")).isEqualTo(410)
    }

    @Test
    fun `a draft past the retention time is not shown`() {
        put("""{"step":"EMAIL","noticeVersion":"v1","legalName":"Old"}""")
        sql("UPDATE onboarding_drafts SET updated_at = now() - interval '31 days'")
        assertThat(list().getInt("total")).isZero()
        assertThat(list().getList<Any>("items")).isEmpty()
    }

    @Test
    fun `bad input is 400 and stores nothing`() {
        listOf(
            """{"step":"EMAIL"}""",
            """{"step":"EMAIL","noticeVersion":" "}""",
            """{"step":"DONE","noticeVersion":"v1"}""",
            """{"noticeVersion":"v1"}""",
            """{"step":"EMAIL","noticeVersion":"v1","legalName":"${"x".repeat(201)}"}""",
            """{"step":"EMAIL","noticeVersion":"v1","email":"${"x".repeat(255)}"}""",
            """{"step":"EMAIL","noticeVersion":"v1","legalName":"a\nb"}""",
            """{"step":"EMAIL","noticeVersion":"v1","legalName":"a\u202eb"}""",
        ).forEach { assertThat(put(it)).describedAs(it).isEqualTo(400) }
        assertThat(count("true")).isZero()
    }

    @Test
    @TestSecurity(user = "viewer", roles = [Roles.VIEWER])
    fun `a viewer can read but not write`() {
        assertThat(list().getInt("total")).isZero()
        assertThat(put("""{"step":"WELCOME","noticeVersion":"v1"}""")).isEqualTo(403)
        assertThat(delete()).isEqualTo(403)
    }

    private fun put(body: String, draftId: UUID = id): Int = given().contentType(ContentType.JSON).body(body)
        .put("/api/v1/onboarding/drafts/$draftId").statusCode

    private fun delete(): Int = given().delete("/api/v1/onboarding/drafts/$id").statusCode

    private fun list(): JsonPath = given().get("/api/v1/onboarding/drafts").then().statusCode(200).extract().jsonPath()

    private fun <T> withConnection(block: (java.sql.Connection) -> T): T {
        val config = ConfigProvider.getConfig()
        return DriverManager.getConnection(
            config.getValue("quarkus.datasource.jdbc.url", String::class.java),
            config.getValue("quarkus.datasource.username", String::class.java),
            config.getValue("quarkus.datasource.password", String::class.java),
        ).use(block)
    }

    private fun sql(statement: String) {
        withConnection { c -> c.createStatement().use { it.executeUpdate(statement) } }
    }

    private fun count(where: String): Int = withConnection { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT count(*) FROM onboarding_drafts WHERE $where").use {
                it.next()
                it.getInt(1)
            }
        }
    }
}
