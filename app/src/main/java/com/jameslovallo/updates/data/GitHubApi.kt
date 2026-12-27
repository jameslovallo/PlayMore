package com.jameslovallo.updates.data

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class HttpResponse(
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
)

/** Thin HTTP boundary so GitHub calls can be replaced with a fake in unit tests. */
interface HttpEngine {
    suspend fun getText(url: String, headers: Map<String, String> = emptyMap()): HttpResponse
    suspend fun download(url: String, dest: File, onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> })
}

class GitHubException(message: String, val code: Int? = null) : Exception(message)

interface GitHubApi {
    /** Returns null when the repository does not exist (HTTP 404). */
    suspend fun repo(fullName: String): RepoInfo?
    suspend fun releases(repo: String): List<ReleaseInfo>
    suspend fun search(query: String): List<RepoSearchResult>
    suspend fun activeBuild(repo: String): ActiveBuild?
}

class GitHubClient(
    private val http: HttpEngine,
    private val tokenProvider: () -> String? = { null },
) : GitHubApi {

    override suspend fun repo(fullName: String): RepoInfo? {
        val response = http.getText("$BASE_URL/repos/$fullName", authHeaders())
        if (response.code == 404) return null
        ensureOk(response)
        val o = JSONObject(response.body)
        return RepoInfo(
            fullName = o.optString("full_name", fullName),
            name = o.optString("name", fullName.substringAfter('/')),
            description = o.stringOrNull("description"),
        )
    }

    override suspend fun releases(repo: String): List<ReleaseInfo> {
        val response = http.getText("$BASE_URL/repos/$repo/releases?per_page=20", authHeaders())
        if (response.code == 404) throw GitHubException("Repository not found on GitHub", 404)
        ensureOk(response)
        val array = JSONArray(response.body)
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::parseRelease)
        }
    }

    override suspend fun search(query: String): List<RepoSearchResult> {
        val qualified = "${query.trim()} archived:false mirror:false"
        val encoded = URLEncoder.encode(qualified, "UTF-8")
        val response = http.getText("$BASE_URL/search/repositories?q=$encoded&per_page=15", authHeaders())
        ensureOk(response)
        val items = JSONObject(response.body).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val o = items.optJSONObject(index) ?: return@mapNotNull null
            RepoSearchResult(
                fullName = o.optString("full_name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                description = o.stringOrNull("description"),
                stars = o.optInt("stargazers_count", 0),
            )
        }
    }

    override suspend fun activeBuild(repo: String): ActiveBuild? {
        val response = http.getText(
            "$BASE_URL/repos/$repo/actions/runs?per_page=20",
            authHeaders(),
        )
        if (response.code == 404) return null
        ensureOk(response)
        val runs = JSONObject(response.body).optJSONArray("workflow_runs") ?: return null
        val parsed = (0 until runs.length()).mapNotNull { index ->
            runs.optJSONObject(index)?.let { parseWorkflowRun(it) }
        }
        val current = parsed.firstOrNull { it.status == "in_progress" }
        if (current == null) {
            // No run is active. Report a failed latest run so the card can show that the action failed.
            val latest = parsed.firstOrNull { it.status == "completed" }
            if (latest != null && latest.conclusion in FAILED_CONCLUSIONS) {
                return ActiveBuild(failed = true, runUrl = latest.htmlUrl)
            }
            return null
        }
        val previous = parsed.firstOrNull { run ->
            run !== current && run.status == "completed" &&
                (current.workflowId == null || run.workflowId == null || run.workflowId == current.workflowId)
        }
        val startedAt = current.startedAt ?: current.createdAt
        val previousDuration = previous?.let { run ->
            val start = run.startedAt ?: run.createdAt
            val end = run.updatedAt
            if (start != null && end != null && end > start) end - start else null
        }
        return ActiveBuild(
            startedAtMillis = startedAt,
            previousDurationMillis = previousDuration,
            runUrl = current.htmlUrl,
        )
    }

    private data class WorkflowRun(
        val status: String,
        val conclusion: String?,
        val workflowId: Long?,
        val createdAt: Long?,
        val startedAt: Long?,
        val updatedAt: Long?,
        val htmlUrl: String?,
    )

    private fun parseWorkflowRun(o: JSONObject): WorkflowRun? {
        val status = o.stringOrNull("status") ?: return null
        return WorkflowRun(
            status = status,
            conclusion = o.stringOrNull("conclusion"),
            workflowId = if (o.has("workflow_id")) o.optLong("workflow_id") else null,
            createdAt = parseIsoTime(o.stringOrNull("created_at")),
            startedAt = parseIsoTime(o.stringOrNull("run_started_at")),
            updatedAt = parseIsoTime(o.stringOrNull("updated_at")),
            htmlUrl = o.stringOrNull("html_url"),
        )
    }

    private fun parseIsoTime(text: String?): Long? =
        text?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private fun authHeaders(): Map<String, String> {
        val token = tokenProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        return mapOf("Authorization" to "Bearer $token")
    }

    private fun ensureOk(response: HttpResponse) {
        if (response.code in 200..299) return
        val remaining = response.headers["x-ratelimit-remaining"]
        val hasToken = !tokenProvider().isNullOrBlank()
        val message = when {
            response.code == 401 ->
                "GitHub did not accept the token. Tap the account icon to add a new token."
            (response.code == 403 || response.code == 429) && remaining == "0" ->
                if (hasToken) "GitHub rate limit reached. Try again later."
                else "GitHub rate limit reached. Tap the account icon to add a token, or try again later."
            response.code == 403 -> "GitHub refused the request (HTTP 403)."
            response.code == 422 -> "GitHub could not search for that text."
            else -> "GitHub request failed (HTTP ${response.code})."
        }
        throw GitHubException(message, response.code)
    }

    companion object {
        const val BASE_URL = "https://api.github.com"
        const val USER_AGENT = "Updates-App"
        private val FAILED_CONCLUSIONS = setOf("failure", "timed_out", "startup_failure")

        internal fun parseRelease(o: JSONObject): ReleaseInfo? {
            val id = o.optLong("id", -1L)
            val tag = o.stringOrNull("tag_name") ?: return null
            val assetsArray = o.optJSONArray("assets") ?: JSONArray()
            val assets = (0 until assetsArray.length()).mapNotNull { index ->
                val a = assetsArray.optJSONObject(index) ?: return@mapNotNull null
                val name = a.stringOrNull("name") ?: return@mapNotNull null
                val url = a.stringOrNull("browser_download_url") ?: return@mapNotNull null
                ReleaseAsset(
                    id = a.optLong("id", -1L),
                    name = name,
                    size = a.optLong("size", -1L),
                    downloadUrl = url,
                    updatedAt = a.optString("updated_at", ""),
                )
            }
            return ReleaseInfo(
                id = if (id >= 0) id else tag.hashCode().toLong(),
                tagName = tag,
                draft = o.optBoolean("draft", false),
                prerelease = o.optBoolean("prerelease", false),
                assets = assets,
            )
        }

        private fun JSONObject.stringOrNull(key: String): String? =
            if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
    }
}

/** Real HTTP using HttpURLConnection, so the app needs no HTTP library. */
class UrlConnectionHttpEngine : HttpEngine {
    override suspend fun getText(url: String, headers: Map<String, String>): HttpResponse = withContext(Dispatchers.IO) {
        val connection = open(url, "application/vnd.github+json", 15_000, 30_000, headers)
        try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val headers = buildMap {
                connection.headerFields.orEmpty().forEach { (key, values) ->
                    if (key != null) put(key.lowercase(), values.firstOrNull().orEmpty())
                }
            }
            HttpResponse(code, body, headers)
        } finally {
            connection.disconnect()
        }
    }

    override suspend fun download(url: String, dest: File, onProgress: (Long, Long) -> Unit) =
        withContext(Dispatchers.IO) {
            val connection = open(url, "application/octet-stream", 20_000, 60_000)
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    throw GitHubException(
                        if (code == 404) "Download not found (HTTP 404)." else "Download failed (HTTP $code).",
                        code,
                    )
                }
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: -1L
                dest.parentFile?.mkdirs()
                var read = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(dest).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            read += count
                            onProgress(read, total)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        }

    private fun open(
        url: String,
        accept: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        headers: Map<String, String> = emptyMap(),
    ): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", GitHubClient.USER_AGENT)
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }
}
