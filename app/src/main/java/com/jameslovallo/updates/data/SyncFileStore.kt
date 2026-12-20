package com.jameslovallo.updates.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Remembers the SAF JSON file used to sync tracked apps across devices. */
interface SyncFileStore {
    fun selectedUri(): String?
    fun select(uri: String)
    suspend fun readSelected(): String?
    suspend fun writeSelected(text: String): Boolean
}

class SharedPreferencesSyncFileStore(context: Context) : SyncFileStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val resolver = appContext.contentResolver

    override fun selectedUri(): String? = prefs.getString(KEY_URI, null)?.takeIf { it.isNotBlank() }

    override fun select(uri: String) {
        val parsed = Uri.parse(uri)
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            resolver.takePersistableUriPermission(parsed, readWrite)
        }.onFailure {
            runCatching {
                resolver.takePersistableUriPermission(parsed, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        prefs.edit().putString(KEY_URI, uri).apply()
    }

    override suspend fun readSelected(): String? = withContext(Dispatchers.IO) {
        val uri = selectedUri()?.let(Uri::parse) ?: return@withContext null
        runCatching {
            resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
    }

    override suspend fun writeSelected(text: String): Boolean = withContext(Dispatchers.IO) {
        val uri = selectedUri()?.let(Uri::parse) ?: return@withContext false
        runCatching {
            val stream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: resolver.openOutputStream(uri)
            stream?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("No output stream")
        }.isSuccess
    }

    private companion object {
        const val PREFS_NAME = "sync_file"
        const val KEY_URI = "uri"
    }
}
