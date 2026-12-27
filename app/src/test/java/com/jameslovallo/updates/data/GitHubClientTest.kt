package com.jameslovallo.updates.data

import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubClientTest {

    private class FakeHttp : HttpEngine {
        val responses = ArrayDeque<HttpResponse>()
        val requestedUrls = mutableListOf<String>()
        val requestedHeaders = mutableListOf<Map<String, String>>()

        override suspend fun getText(url: String, headers: Map<String, String>): HttpResponse {
            requestedUrls += url
            requestedHeaders += headers
            return responses.removeFirst()
        }

        override suspend fun download(url: String, dest: File, onProgress: (Long, Long) -> Unit) {
            error("not used")
        }
    }

    private val releasesJson = """
        [
          {
            "id": 500,
            "tag_name": "v2.1.0",
            "draft": false,
            "prerelease": false,
            "assets": [
              {"id": 9001, "name": "app-arm64-v8a.apk", "size": 123456, "browser_download_url": "https://github.com/o/a/releases/download/v2.1.0/app-arm64-v8a.apk", "updated_at": "2026-01-01T00:00:00Z"},
              {"id": 9002, "name": "app-armeabi-v7a.apk", "size": 100000, "browser_download_url": "https://github.com/o/a/releases/download/v2.1.0/app-armeabi-v7a.apk", "updated_at": "2026-01-01T00:00:00Z"}
            ]
          },
          {
            "id": 499,
            "tag_name": "v2.0.0",
            "draft": false,
            "prerelease": false,
            "assets": []
          }
        ]
    """.trimIndent()

    @Test
    fun parsesReleasesAndAssets() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(200, releasesJson)
        val client = GitHubClient(http)

        val releases = client.releases("owner/app")

        assertEquals(listOf("https://api.github.com/repos/owner/app/releases?per_page=20"), http.requestedUrls)
        assertEquals(2, releases.size)
        val first = releases.first()
        assertEquals(500L, first.id)
        assertEquals("v2.1.0", first.tagName)
        assertEquals(2, first.assets.size)
        assertEquals(9001L, first.assets[0].id)
        assertEquals("app-arm64-v8a.apk", first.assets[0].name)
        assertEquals(123456L, first.assets[0].size)
        assertEquals("https://github.com/o/a/releases/download/v2.1.0/app-arm64-v8a.apk", first.assets[0].downloadUrl)
        assertTrue(releases[1].assets.isEmpty())
    }

    @Test
    fun repoReturnsNullOnNotFoundAndParsesInfo() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(404, """{"message":"Not Found"}""")
        http.responses += HttpResponse(200, """{"full_name":"Owner/App","name":"App","description":"A small app"}""")
        val client = GitHubClient(http)

        assertNull(client.repo("owner/missing"))
        val info = client.repo("Owner/App")!!
        assertEquals("Owner/App", info.fullName)
        assertEquals("App", info.name)
        assertEquals("A small app", info.description)
    }

    @Test
    fun searchParsesItemsAndEncodesTheQuery() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(
            200,
            """{"items":[{"full_name":"owner/firefox","description":"A browser","stargazers_count":42},{"full_name":"owner/tool"}]}""",
        )
        val client = GitHubClient(http)

        val results = client.search("fire fox")

        assertEquals(
            "https://api.github.com/search/repositories?q=fire+fox+archived%3Afalse+mirror%3Afalse&per_page=15",
            http.requestedUrls.single(),
        )
        assertEquals(2, results.size)
        assertEquals("owner/firefox", results[0].fullName)
        assertEquals("A browser", results[0].description)
        assertEquals(42, results[0].stars)
        assertNull(results[1].description)
    }

    @Test
    fun readsRunningWorkflowRunTimeAndPreviousRunDuration() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(
            200,
            """{"total_count":2,"workflow_runs":[
                {"id":2,"workflow_id":7,"status":"in_progress","html_url":"https://github.com/owner/app/actions/runs/2","created_at":"2026-01-01T10:00:00Z","run_started_at":"2026-01-01T10:00:05Z","updated_at":"2026-01-01T10:01:00Z"},
                {"id":1,"workflow_id":7,"status":"completed","conclusion":"success","created_at":"2026-01-01T09:00:00Z","run_started_at":"2026-01-01T09:00:10Z","updated_at":"2026-01-01T09:02:10Z"}
            ]}""",
        )
        http.responses += HttpResponse(
            200,
            """{"total_count":1,"workflow_runs":[{"id":3,"status":"completed","created_at":"2026-01-01T09:00:00Z","updated_at":"2026-01-01T09:01:00Z"}]}""",
        )
        http.responses += HttpResponse(404, "{}")
        val client = GitHubClient(http)

        val active = client.activeBuild("owner/app")
        assertEquals(java.time.Instant.parse("2026-01-01T10:00:05Z").toEpochMilli(), active?.startedAtMillis)
        assertEquals(120_000L, active?.previousDurationMillis)
        assertEquals("https://github.com/owner/app/actions/runs/2", active?.runUrl)
        assertNull(client.activeBuild("owner/app"))
        assertNull(client.activeBuild("owner/other"))
        assertEquals(
            listOf(
                "https://api.github.com/repos/owner/app/actions/runs?per_page=20",
                "https://api.github.com/repos/owner/app/actions/runs?per_page=20",
                "https://api.github.com/repos/owner/other/actions/runs?per_page=20",
            ),
            http.requestedUrls,
        )
    }

    @Test
    fun reportsFailedLatestWorkflowRun() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(
            200,
            """{"total_count":2,"workflow_runs":[
                {"id":5,"status":"completed","conclusion":"failure","html_url":"https://github.com/owner/app/actions/runs/5","created_at":"2026-01-01T10:00:00Z","updated_at":"2026-01-01T10:01:00Z"},
                {"id":4,"status":"completed","conclusion":"success","html_url":"https://github.com/owner/app/actions/runs/4","created_at":"2026-01-01T09:00:00Z","updated_at":"2026-01-01T09:01:00Z"}
            ]}""",
        )
        val client = GitHubClient(http)

        val state = client.activeBuild("owner/app")
        assertEquals(true, state?.failed)
        assertEquals("https://github.com/owner/app/actions/runs/5", state?.runUrl)
    }

    @Test
    fun reportsRateLimitAndHttpErrorsWithReadableMessages() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(403, "{}", mapOf("x-ratelimit-remaining" to "0"))
        http.responses += HttpResponse(403, "{}", mapOf("x-ratelimit-remaining" to "0"))
        http.responses += HttpResponse(500, "oops")
        var token: String? = null
        val client = GitHubClient(http) { token }

        try {
            client.releases("owner/app")
            fail("expected GitHubException")
        } catch (e: GitHubException) {
            assertEquals("GitHub rate limit reached. Tap the account icon to add a token, or try again later.", e.message)
        }

        token = "ghp_test_token"
        try {
            client.releases("owner/app")
            fail("expected GitHubException")
        } catch (e: GitHubException) {
            assertEquals("GitHub rate limit reached. Try again later.", e.message)
        }

        try {
            client.search("app")
            fail("expected GitHubException")
        } catch (e: GitHubException) {
            assertEquals("GitHub request failed (HTTP 500).", e.message)
        }
    }

    @Test
    fun addsBearerTokenAndReportsRejectedToken() = runTest {
        val http = FakeHttp()
        http.responses += HttpResponse(200, "{}")
        http.responses += HttpResponse(200, "{}")
        http.responses += HttpResponse(401, "{}")
        var token: String? = null
        val client = GitHubClient(http) { token }

        client.repo("owner/app")
        token = "  ghp_test_token  "
        client.repo("owner/app")

        assertTrue(http.requestedHeaders[0].isEmpty())
        assertEquals("Bearer ghp_test_token", http.requestedHeaders[1]["Authorization"])

        try {
            client.releases("owner/app")
            fail("expected GitHubException")
        } catch (e: GitHubException) {
            assertEquals("GitHub did not accept the token. Tap the account icon to add a new token.", e.message)
        }
    }
}
