package com.jameslovallo.updates.data

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Small JSON file store. The list is tiny (a few apps), so a full rewrite on each change is enough. */
class AppStore(private val file: File) {
    @Synchronized
    fun load(): List<TrackedApp> = runCatching {
        if (file.exists()) AppJson.decode(file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    @Synchronized
    fun save(apps: List<TrackedApp>) {
        file.parentFile?.mkdirs()
        val text = AppJson.encode(apps)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}

/** Contents of the shared backup file: the tracked apps and the optional GitHub token. */
data class BackupFile(
    val apps: List<TrackedApp>,
    val githubToken: String?,
)

/**
 * Encodes and decodes the shared apps file. New files are a JSON object with the apps and the GitHub token,
 * so devices that share the file also share the token. A plain JSON array of apps from older versions is
 * still accepted.
 */
object BackupJson {
    fun encode(apps: List<TrackedApp>, githubToken: String?): String {
        val o = JSONObject()
        o.put("version", 1)
        githubToken?.trim()?.takeIf { it.isNotEmpty() }?.let { o.put("githubToken", it) }
        o.put("apps", JSONArray(AppJson.encode(apps)))
        return o.toString(2)
    }

    fun decode(text: String): BackupFile {
        val trimmed = text.trim()
        if (trimmed.startsWith("[")) return BackupFile(AppJson.decode(trimmed), githubToken = null)
        val o = JSONObject(trimmed)
        val appsArray = o.optJSONArray("apps") ?: JSONArray()
        val token = if (!o.has("githubToken") || o.isNull("githubToken")) {
            null
        } else {
            o.optString("githubToken").trim().takeIf { it.isNotEmpty() }
        }
        return BackupFile(AppJson.decode(appsArray.toString()), token)
    }
}

object AppJson {
    fun encode(apps: List<TrackedApp>): String {
        val array = JSONArray()
        for (app in apps) {
            val o = JSONObject()
            o.put("repo", app.repo)
            o.put("name", app.name)
            app.packageName?.let { o.put("packageName", it) }
            app.versionName?.let { o.put("versionName", it) }
            app.versionCode?.let { o.put("versionCode", it) }
            app.iconFile?.let { o.put("iconFile", it) }
            app.installedKey?.let { o.put("installedKey", it) }
            app.latestKey?.let { o.put("latestKey", it) }
            app.latestTag?.let { o.put("latestTag", it) }
            o.put("updateAvailable", app.updateAvailable)
            app.pendingKey?.let { o.put("pendingKey", it) }
            app.pendingVersionCode?.let { o.put("pendingVersionCode", it) }
            app.pendingVersionName?.let { o.put("pendingVersionName", it) }
            app.pendingPackageName?.let { o.put("pendingPackageName", it) }
            app.pendingIconFile?.let { o.put("pendingIconFile", it) }
            app.pendingName?.let { o.put("pendingName", it) }
            array.put(o)
        }
        return array.toString(2)
    }

    fun decode(text: String): List<TrackedApp> {
        val array = JSONArray(text)
        val result = ArrayList<TrackedApp>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val repo = o.stringOrNull("repo") ?: continue
            result += TrackedApp(
                repo = repo,
                name = o.stringOrNull("name") ?: repo.substringAfter('/'),
                packageName = o.stringOrNull("packageName"),
                versionName = o.stringOrNull("versionName"),
                versionCode = o.longOrNull("versionCode"),
                iconFile = o.stringOrNull("iconFile"),
                installedKey = o.stringOrNull("installedKey"),
                latestKey = o.stringOrNull("latestKey"),
                latestTag = o.stringOrNull("latestTag"),
                updateAvailable = o.optBoolean("updateAvailable", false),
                pendingKey = o.stringOrNull("pendingKey"),
                pendingVersionCode = o.longOrNull("pendingVersionCode"),
                pendingVersionName = o.stringOrNull("pendingVersionName"),
                pendingPackageName = o.stringOrNull("pendingPackageName"),
                pendingIconFile = o.stringOrNull("pendingIconFile"),
                pendingName = o.stringOrNull("pendingName"),
            )
        }
        return result
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.longOrNull(key: String): Long? =
        if (!has(key) || isNull(key)) null else optLong(key)
}
