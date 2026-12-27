package com.jameslovallo.updates

import com.jameslovallo.updates.data.ActiveBuild
import com.jameslovallo.updates.data.GitHubApi
import com.jameslovallo.updates.data.GitHubAuth
import com.jameslovallo.updates.data.ReleaseAsset
import com.jameslovallo.updates.data.ReleaseInfo
import com.jameslovallo.updates.data.RepoInfo
import com.jameslovallo.updates.data.RepoSearchResult
import com.jameslovallo.updates.data.SyncFileStore
import com.jameslovallo.updates.data.TrackedApp
import com.jameslovallo.updates.data.UpdateNotifier
import com.jameslovallo.updates.data.UpdateStage
import com.jameslovallo.updates.update.ApkArchiveInfo
import com.jameslovallo.updates.update.AppUpdater
import com.jameslovallo.updates.update.InstalledInfo
import com.jameslovallo.updates.update.PackageInspector
import com.jameslovallo.updates.update.UpdateOutcome
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FakeGitHubAuth(initialToken: String? = null) : GitHubAuth {
    private val _hasToken = MutableStateFlow(!initialToken.isNullOrBlank())
    override val hasToken: StateFlow<Boolean> = _hasToken
    var storedToken: String? = initialToken

    override fun token(): String? = storedToken

    override fun saveToken(token: String) {
        storedToken = token.trim()
        _hasToken.value = storedToken!!.isNotEmpty()
    }

    override fun clearToken() {
        storedToken = null
        _hasToken.value = false
    }
}

class FakeGitHub : GitHubApi {
    val repos = mutableMapOf<String, RepoInfo>()
    val releasesByRepo = mutableMapOf<String, List<ReleaseInfo>>()
    var searchResults: List<RepoSearchResult> = emptyList()
    var failure: Exception? = null
    val searchQueries = mutableListOf<String>()
    val activeBuilds = mutableMapOf<String, ActiveBuild>()

    override suspend fun repo(fullName: String): RepoInfo? {
        failure?.let { throw it }
        return repos.entries.firstOrNull { it.key.equals(fullName, ignoreCase = true) }?.value
    }

    override suspend fun releases(repo: String): List<ReleaseInfo> {
        failure?.let { throw it }
        return releasesByRepo[repo.lowercase()].orEmpty()
    }

    override suspend fun search(query: String): List<RepoSearchResult> {
        failure?.let { throw it }
        searchQueries += query
        return searchResults
    }

    override suspend fun activeBuild(repo: String): ActiveBuild? {
        failure?.let { throw it }
        return activeBuilds[repo.lowercase()]
    }
}

class FakeSyncFileStore(var uri: String? = null, var content: String? = null) : SyncFileStore {
    var writes = 0

    override fun selectedUri(): String? = uri

    override fun select(uri: String) {
        this.uri = uri
    }

    override suspend fun readSelected(): String? = content

    override suspend fun writeSelected(text: String): Boolean {
        content = text
        writes += 1
        return true
    }
}

class FakePackages : PackageInspector {
    val installed = mutableMapOf<String, InstalledInfo>()
    var abis: List<String> = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

    override fun installedInfo(packageName: String): InstalledInfo? = installed[packageName]

    override fun archiveInfo(apkFile: File): ApkArchiveInfo? = null

    override fun deviceAbis(): List<String> = abis
}

class FakeUpdater : AppUpdater {
    var silent = false
    val calls = mutableListOf<Call>()
    var outcome: (TrackedApp, String, ReleaseAsset) -> UpdateOutcome =
        { _, _, _ -> UpdateOutcome.Failed("no outcome configured") }
    var cleanups = 0

    class Call(
        val app: TrackedApp,
        val assetKey: String,
        val asset: ReleaseAsset,
        val allowPermissionRequest: Boolean,
    )

    override fun canInstallSilently(): Boolean = silent

    override suspend fun update(
        app: TrackedApp,
        assetKey: String,
        asset: ReleaseAsset,
        onStage: (UpdateStage) -> Unit,
        allowPermissionRequest: Boolean,
    ): UpdateOutcome {
        calls += Call(app, assetKey, asset, allowPermissionRequest)
        onStage(UpdateStage.DOWNLOADING)
        onStage(UpdateStage.INSTALLING)
        return outcome(app, assetKey, asset)
    }

    override fun cleanup() {
        cleanups += 1
    }
}

class FakeNotifier : UpdateNotifier {
    val updates = mutableListOf<TrackedApp>()
    val builds = mutableListOf<Pair<TrackedApp, ActiveBuild>>()
    val cancelledUpdates = mutableListOf<String>()
    val cancelledBuilds = mutableListOf<String>()

    override fun notifyUpdate(app: TrackedApp) {
        updates += app
    }

    override fun notifyBuild(app: TrackedApp, build: ActiveBuild) {
        builds += app to build
    }

    override fun cancelUpdate(repo: String) {
        cancelledUpdates += repo
    }

    override fun cancelBuild(repo: String) {
        cancelledBuilds += repo
    }
}

fun asset(name: String, id: Long, url: String = "https://example.test/$name") =
    ReleaseAsset(id = id, name = name, size = 1234, downloadUrl = url)

fun release(
    id: Long,
    tag: String,
    vararg assets: ReleaseAsset,
    prerelease: Boolean = false,
    draft: Boolean = false,
) = ReleaseInfo(id = id, tagName = tag, draft = draft, prerelease = prerelease, assets = assets.toList())
