package com.jameslovallo.updates.ui

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jameslovallo.updates.data.ActiveBuild
import com.jameslovallo.updates.data.GitHubAuth
import com.jameslovallo.updates.data.RepoInput
import com.jameslovallo.updates.data.RepoSearchResult
import com.jameslovallo.updates.data.SyncFileStore
import com.jameslovallo.updates.data.TrackedApp
import com.jameslovallo.updates.data.UpdateProgress
import com.jameslovallo.updates.data.UpdateStage
import com.jameslovallo.updates.data.UpdatesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Loads a saved app icon. Kept as an interface so the ViewModel can be tested on the JVM. */
interface IconLoader {
    fun load(path: String): ImageBitmap?
}

class FileIconLoader : IconLoader {
    override fun load(path: String): ImageBitmap? =
        runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
}

data class UiMessage(val id: Long, val text: String)

data class AppTileUi(
    val repo: String,
    val name: String,
    val packageName: String? = null,
    val version: String,
    val author: String = repo.substringBefore('/'),
    val nextVersion: String? = null,
    val icon: ImageBitmap? = null,
    val installed: Boolean = true,
    val updateAvailable: Boolean = false,
    val stage: UpdateStage? = null,
    val error: String? = null,
    val actionUrl: String? = null,
    val buildInProgress: Boolean = false,
    val buildFailed: Boolean = false,
    val buildStartedAtMillis: Long? = null,
    val previousBuildDurationMillis: Long? = null,
)

data class UpdatesUiState(
    val apps: List<AppTileUi> = emptyList(),
    val isSearching: Boolean = false,
    val query: String = "",
    val directRepo: String? = null,
    val searchResults: List<RepoSearchResult> = emptyList(),
    val isSearchLoading: Boolean = false,
    val searchError: String? = null,
    val message: UiMessage? = null,
    val confirmRemove: String? = null,
    val hasGithubToken: Boolean = false,
    val isSyncing: Boolean = false,
)

private data class SearchState(
    val query: String = "",
    val results: List<RepoSearchResult> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

private data class LoadedIcon(val path: String, val bitmap: ImageBitmap)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class UpdatesViewModel(
    private val repository: UpdatesRepository,
    private val iconLoader: IconLoader,
    private val auth: GitHubAuth,
    private val syncFileStore: SyncFileStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val buildPollMillis: Long = BUILD_POLL_MS,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val searching = MutableStateFlow(false)
    private val searchState = MutableStateFlow(SearchState())
    private val icons = MutableStateFlow<Map<String, LoadedIcon>>(emptyMap())
    private val message = MutableStateFlow<UiMessage?>(null)
    private val confirmRemove = MutableStateFlow<String?>(null)
    private val isSyncing = MutableStateFlow(false)
    private val syncMutex = Mutex()
    private var nextMessageId = 0L

    private val trackedApps = combine(
        repository.apps,
        repository.activeBuilds,
        repository.failedBuilds,
    ) { apps, builds, failed ->
        apps.map { app ->
            val key = app.repo.lowercase()
            Triple(app, builds[key], failed[key])
        }
    }

    private val coreState = combine(
        trackedApps,
        repository.progress,
        icons,
        searching,
        searchState,
    ) { apps, progress, icons, isSearching, search ->
        val searchQuery = if (isSearching) search.query else ""
        UpdatesUiState(
            apps = apps.map { (app, activeBuild, failedBuild) ->
                app.toTile(progress[app.repo], icons[app.repo]?.bitmap, activeBuild, failedBuild)
            }.sortedWith(
                compareBy(
                    { it.repo.substringBefore('/').lowercase() },
                    { it.name.lowercase() },
                ),
            ),
            isSearching = isSearching,
            query = searchQuery,
            directRepo = if (isSearching) RepoInput.parse(searchQuery) else null,
            searchResults = search.results,
            isSearchLoading = search.loading,
            searchError = search.error,
        )
    }

    val uiState: StateFlow<UpdatesUiState> = combine(
        coreState,
        message,
        confirmRemove,
        auth.hasToken,
        isSyncing,
    ) { state, msg, remove, hasToken, syncing ->
        state.copy(message = msg, confirmRemove = remove, hasGithubToken = hasToken, isSyncing = syncing)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UpdatesUiState())

    init {
        viewModelScope.launch {
            repository.events.collect { text -> emitMessage(text) }
        }
        viewModelScope.launch {
            repository.apps.collect { apps -> syncIcons(apps) }
        }
        viewModelScope.launch {
            searching
                .flatMapLatest { isSearching -> if (isSearching) query.debounce(DEBOUNCE_MS).distinctUntilChanged() else flowOf("") }
                .collectLatest { text -> runSearch(text) }
        }
        viewModelScope.launch {
            syncAndCheck(announce = false)
        }
        if (buildPollMillis > 0L) {
            viewModelScope.launch {
                repository.activeBuilds
                    .map { it.isNotEmpty() }
                    .distinctUntilChanged()
                    .collectLatest { hasRunning ->
                        while (hasRunning) {
                            delay(buildPollMillis)
                            try {
                                repository.refreshRunningBuilds()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Keep polling while the action may still run.
                            }
                        }
                    }
            }
        }
    }

    fun onSearchOpen() {
        query.value = ""
        searchState.value = SearchState()
        searching.value = true
    }

    fun onSearchClose() {
        searching.value = false
        query.value = ""
        searchState.value = SearchState()
    }

    fun onQueryChange(text: String) {
        query.value = text
        if (text.isBlank() || RepoInput.parse(text) != null) {
            searchState.value = SearchState(query = text)
        } else {
            searchState.update { it.copy(query = text) }
        }
    }

    fun onAddRepo(input: String) {
        onSearchClose()
        viewModelScope.launch { repository.addApp(input) }
    }

    fun onAppClick(repo: String) {
        viewModelScope.launch {
            repository.updateApp(repo)
            repository.refreshBuildStatus()
        }
    }

    /** Runs an update asked for by a notification action. Waits for a running check instead of skipping. */
    fun onUpdateRequest(repo: String) {
        viewModelScope.launch {
            repository.updateApp(repo, waitForLock = true)
            repository.refreshBuildStatus()
        }
    }

    fun onAppLongPress(repo: String) {
        confirmRemove.value = repo
    }

    fun onRemoveConfirmed() {
        val repo = confirmRemove.value ?: return
        confirmRemove.value = null
        viewModelScope.launch { repository.removeApp(repo) }
    }

    fun onRemoveDismissed() {
        confirmRemove.value = null
    }

    fun onMessageShown(id: Long) {
        if (message.value?.id == id) message.value = null
    }

    fun onSaveToken(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        auth.saveToken(clean)
        emitMessage("GitHub token saved")
    }

    fun onClearToken() {
        auth.clearToken()
        emitMessage("GitHub token removed")
    }

    /** Returns the tracked apps and the GitHub token as JSON, ready to write to the user's selected file. */
    fun exportAppsJson(): String = repository.exportJson(auth.token())

    fun onExportFinished(success: Boolean) {
        emitMessage(if (success) "Apps exported" else "Could not export apps")
    }

    /** Syncs with the saved JSON file and checks every app for updates. */
    fun onPullRefresh() {
        viewModelScope.launch { syncAndCheck(announce = true) }
    }

    /** Remembers a newly chosen SAF JSON file, then syncs with it and checks every app. */
    fun onSyncFileSelected(uri: String) {
        viewModelScope.launch {
            syncFileStore.select(uri)
            syncAndCheck(announce = true)
        }
    }

    private suspend fun syncAndCheck(announce: Boolean) {
        if (!syncMutex.tryLock()) return
        isSyncing.value = true
        try {
            val hasFile = syncFileStore.selectedUri() != null
            var readOk = false
            if (hasFile) {
                val text = syncFileStore.readSelected()
                if (text == null) {
                    if (announce) emitMessage("Could not read apps file")
                } else {
                    val token = repository.syncFromJson(text, checkNewApps = false, announce = announce)
                    if (token != null && token != auth.token()) {
                        auth.saveToken(token)
                    }
                    readOk = true
                }
            }
            repository.refreshAndCheck(allowSilentInstall = true)
            if (readOk) {
                val written = syncFileStore.writeSelected(repository.exportJson(auth.token()))
                if (!written && announce) emitMessage("Could not write apps file")
            }
        } finally {
            isSyncing.value = false
            syncMutex.unlock()
        }
    }

    private fun emitMessage(text: String) {
        nextMessageId += 1
        message.value = UiMessage(nextMessageId, text)
    }

    /** Called when the app comes back to the foreground, to pick up installs and start a fresh build check. */
    fun onResume() {
        viewModelScope.launch {
            repository.refreshInstalled()
            repository.refreshBuildStatus()
        }
    }

    private suspend fun runSearch(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || !searching.value) {
            searchState.value = SearchState(query = raw)
            return
        }
        // "owner/name" and GitHub URLs are handled by the direct-add row; no repo search is needed.
        if (RepoInput.parse(text) != null) {
            searchState.value = SearchState(query = text)
            return
        }
        searchState.value = SearchState(query = text, loading = true)
        val result = repository.search(text)
        if (!searching.value || query.value.trim() != text) return
        searchState.value = result.fold(
            onSuccess = { SearchState(query = text, results = it) },
            onFailure = {
                SearchState(
                    query = text,
                    error = it.message?.takeIf { message -> message.isNotBlank() } ?: "Search failed",
                )
            },
        )
    }

    private suspend fun syncIcons(apps: List<TrackedApp>) {
        val wanted = apps.mapNotNull { app -> app.iconFile?.let { app.repo to it } }.toMap()
        icons.update { current -> current.filterKeys { it in wanted.keys } }
        for ((repo, path) in wanted) {
            if (icons.value[repo]?.path == path) continue
            val bitmap = withContext(ioDispatcher) { iconLoader.load(path) }
            if (bitmap == null) {
                icons.update { it - repo }
            } else {
                icons.update { it + (repo to LoadedIcon(path, bitmap)) }
            }
        }
    }

    private fun TrackedApp.toTile(
        progress: UpdateProgress?,
        icon: ImageBitmap?,
        activeBuild: ActiveBuild?,
        failedBuild: ActiveBuild?,
    ): AppTileUi {
        val currentVersion = versionName?.trim()?.takeIf { it.isNotBlank() }
        val latestVersion = latestTag?.removePrefix("v")?.trim()?.takeIf { it.isNotBlank() }
        // A release with the same version name is not an update the tile should show.
        val sameVersion = currentVersion != null && latestVersion != null &&
            currentVersion.removePrefix("v").equals(latestVersion, ignoreCase = true)
        return AppTileUi(
            repo = repo,
            name = name,
            packageName = pendingPackageName ?: packageName,
            version = currentVersion.orEmpty(),
            author = repo.substringBefore('/'),
            nextVersion = latestVersion?.takeIf { !sameVersion },
            icon = icon,
            installed = versionName != null,
            updateAvailable = updateAvailable && !sameVersion,
            stage = progress?.stage,
            error = progress?.error,
            actionUrl = activeBuild?.runUrl ?: failedBuild?.runUrl,
            buildInProgress = activeBuild != null,
            buildFailed = activeBuild == null && failedBuild != null,
            buildStartedAtMillis = activeBuild?.startedAtMillis,
            previousBuildDurationMillis = activeBuild?.previousDurationMillis,
        )
    }

    companion object {
        private const val DEBOUNCE_MS = 400L
        private const val BUILD_POLL_MS = 15_000L

        fun factory(
            repository: UpdatesRepository,
            auth: GitHubAuth,
            syncFileStore: SyncFileStore,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { UpdatesViewModel(repository, FileIconLoader(), auth, syncFileStore) }
        }
    }
}
