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
