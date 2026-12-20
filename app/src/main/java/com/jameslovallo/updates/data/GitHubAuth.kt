package com.jameslovallo.updates.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Holds the optional GitHub token that raises the GitHub API rate limit. */
interface GitHubAuth {
    val hasToken: StateFlow<Boolean>
    fun token(): String?
    fun saveToken(token: String)
    fun clearToken()
}

/** Saves the token in app-private storage. The apps file export can include the token to share it. */
class SharedPreferencesGitHubAuth(context: Context) : GitHubAuth {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _hasToken = MutableStateFlow(readToken() != null)
    override val hasToken: StateFlow<Boolean> = _hasToken.asStateFlow()

    override fun token(): String? = readToken()

    override fun saveToken(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) {
            clearToken()
            return
        }
        prefs.edit().putString(KEY_TOKEN, clean).apply()
        _hasToken.value = true
    }

    override fun clearToken() {
        prefs.edit().remove(KEY_TOKEN).apply()
        _hasToken.value = false
    }

    private fun readToken(): String? =
        prefs.getString(KEY_TOKEN, null)?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val PREFS_NAME = "github_auth"
        const val KEY_TOKEN = "token"
    }
}
