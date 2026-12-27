package com.jameslovallo.updates.data

import android.content.pm.PackageInstaller
import com.jameslovallo.updates.update.AbiSelector
import com.jameslovallo.updates.update.AppUpdater
import com.jameslovallo.updates.update.AssetChoice
import com.jameslovallo.updates.update.InstallMeta
import com.jameslovallo.updates.update.PackageInspector
import com.jameslovallo.updates.update.UpdateOutcome
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private data class PickedRelease(
    val release: ReleaseInfo,
    val asset: ReleaseAsset,
    val assetKey: String,
)

private sealed interface PickResult {
    data class Ok(val picked: PickedRelease) : PickResult
    data class Failed(val message: String) : PickResult
}

/**
 * Holds the tracked apps and runs the check/update flow. All state changes go through this class, so the UI
 * only has to observe [apps] and [progress]. Network, disk and package-manager work runs on Dispatchers.IO.
 */
class UpdatesRepository(
    private val store: AppStore,
    private val github: GitHubApi,
    private val updater: AppUpdater,
    private val packages: PackageInspector,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val notifier: UpdateNotifier = NoOpNotifier,
) {
    private val saveLock = Any()
    private val locks = ConcurrentHashMap<String, Mutex>()

    private val _apps = MutableStateFlow(store.load())
    val apps: StateFlow<List<TrackedApp>> = _apps.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, UpdateProgress>>(emptyMap())
    val progress: StateFlow<Map<String, UpdateProgress>> = _progress.asStateFlow()

    private val _activeBuilds = MutableStateFlow<Map<String, ActiveBuild>>(emptyMap())
    val activeBuilds: StateFlow<Map<String, ActiveBuild>> = _activeBuilds.asStateFlow()

    private val _failedBuilds = MutableStateFlow<Map<String, ActiveBuild>>(emptyMap())
    val failedBuilds: StateFlow<Map<String, ActiveBuild>> = _failedBuilds.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events.asSharedFlow()

    // ---- Checks ----

    /** True when updates can be installed in the background without a system installer dialog. */
    fun canInstallSilently(): Boolean = updater.canInstallSilently()

    /** Reads installed versions and finishes any pending system install whose result broadcast was missed. */
    suspend fun refreshInstalled() = withContext(ioDispatcher) {
        val before = _apps.value.associateBy { it.repo.lowercase() }
        commitApps { list -> list.map { reconcile(it) } }
        for (app in _apps.value) {
            val previous = before[app.repo.lowercase()] ?: continue
            syncUpdateNotification(previous, app)
        }
    }

    /** Foreground start: refresh installed state, then check every app. Silent installs happen only if Shizuku allows. */
    suspend fun refreshAndCheck(allowSilentInstall: Boolean) {
        refreshInstalled()
        for (app in _apps.value) {
            try {
                checkAppInternal(app.repo, allowSilentInstall)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A single failing app must not stop the other checks.
            }
        }
        refreshBuildStatus()
    }

    /** Background worker: check every app and silently install updates when Shizuku permission is granted. */
    suspend fun backgroundUpdate() {
        try {
            refreshAndCheck(allowSilentInstall = true)
        } finally {
            updater.cleanup()
        }
    }

    /** Checks each tracked repo for a running GitHub Actions workflow. Failures keep the last known state. */
    suspend fun refreshBuildStatus() = withContext(ioDispatcher) {
        val apps = _apps.value
        if (apps.isEmpty()) {
            _activeBuilds.value = emptyMap()
            _failedBuilds.value = emptyMap()
            return@withContext
        }
        val current = apps.map { it.repo.lowercase() }.toSet()
        val previous = _activeBuilds.value
        val previousFailed = _failedBuilds.value
        val checked = fetchBuildStates(apps.map { it.repo }, previous, previousFailed)
        val next = checked.mapNotNull { (repo, state) ->
            if (repo in current && state != null && !state.failed) repo to state else null
        }.toMap()
        val nextFailed = checked.mapNotNull { (repo, state) ->
            if (repo in current && state != null && state.failed) repo to state else null
        }.toMap()
        val started = next.keys.filter { it !in previous.keys }
        val finished = previous.keys.filter { it in current && it !in next.keys }
        _activeBuilds.value = next
        _failedBuilds.value = nextFailed
        notifyBuildChanges(started, next, finished)
        refreshReleasesFor(finished)
    }

    /** Polls only the repos with a running action and clears each action once it finishes. */
    suspend fun refreshRunningBuilds() = withContext(ioDispatcher) {
        val previous = _activeBuilds.value
        if (previous.isEmpty()) return@withContext
        val current = _apps.value.map { it.repo.lowercase() }.toSet()
        val running = previous.keys.filter { it in current }
        val previousFailed = _failedBuilds.value
        val checked = fetchBuildStates(running, previous, previousFailed)
        val next = previous.toMutableMap()
        val nextFailed = previousFailed.toMutableMap()
        val finished = mutableListOf<String>()
        for (repo in running) {
            val state = checked[repo]
            when {
                state == null -> {
                    next.remove(repo)
                    nextFailed.remove(repo)
                    finished += repo
                }

                state.failed -> {
                    next.remove(repo)
                    nextFailed[repo] = state
                    finished += repo
                }

                else -> {
                    next[repo] = state
                    nextFailed.remove(repo)
                }
            }
        }
        next.keys.retainAll(current)
        nextFailed.keys.retainAll(current)
        val snapshot = next.toMap()
        _activeBuilds.value = snapshot
        _failedBuilds.value = nextFailed.toMap()
        val started = snapshot.keys.filter { it !in previous.keys }
        notifyBuildChanges(started, snapshot, finished)
        refreshReleasesFor(finished)
    }

    /** Posts build notifications for newly started actions and clears them when actions finish. */
    private fun notifyBuildChanges(
        started: List<String>,
        active: Map<String, ActiveBuild>,
        finished: List<String>,
    ) {
        for (repo in started) {
            val app = findApp(repo) ?: continue
            val build = active[repo] ?: continue
            notifier.notifyBuild(app, build)
        }
        for (repo in finished) {
            notifier.cancelBuild(findApp(repo)?.repo ?: repo)
        }
    }

    private suspend fun fetchBuildStates(
        repos: List<String>,
        previousActive: Map<String, ActiveBuild>,
        previousFailed: Map<String, ActiveBuild>,
    ): Map<String, ActiveBuild?> {
        val gate = Semaphore(BUILD_CHECK_CONCURRENCY)
        return coroutineScope {
            repos.map { repo ->
                async {
                    gate.withPermit {
                        val state = try {
                            github.activeBuild(repo)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            previousActive[repo.lowercase()] ?: previousFailed[repo.lowercase()]
                        }
                        repo.lowercase() to state
                    }
                }
            }.awaitAll().toMap()
        }
    }

    /** After an action ends, checks the latest release so the card can show that an update is ready. */
    private suspend fun refreshReleasesFor(repos: List<String>) {
        for (repo in repos) {
            val initial = findApp(repo) ?: continue
            val lock = lockFor(initial.repo)
            if (!lock.tryLock()) continue
            try {
                val app = refreshOne(initial.repo) ?: continue
                if (_progress.value[app.repo]?.stage == UpdateStage.AWAITING_CONFIRMATION) continue
                val picked = (safePick(app) as? PickResult.Ok)?.picked ?: continue
                val current = findApp(app.repo) ?: continue
                val available = current.installedKey == null || current.installedKey != picked.assetKey
                val marked = current.copy(
                    latestKey = picked.assetKey,
                    latestTag = picked.release.tagName,
                    updateAvailable = available,
                )
                commitApp(marked)
                syncUpdateNotification(current, marked)
            } finally {
                lock.unlock()
            }
        }
    }

    private suspend fun checkAppInternal(repo: String, allowSilentInstall: Boolean): Boolean =
        withContext(ioDispatcher) {
            val initial = findApp(repo) ?: return@withContext false
            val lock = lockFor(initial.repo)
            if (!lock.tryLock()) return@withContext false
            try {
                val app = refreshOne(initial.repo) ?: return@withContext false
                if (_progress.value[app.repo]?.stage == UpdateStage.AWAITING_CONFIRMATION) {
                    return@withContext app.updateAvailable
                }
                setProgress(app.repo, UpdateProgress(UpdateStage.CHECKING))
                when (val result = safePick(app)) {
                    is PickResult.Failed -> {
                        setProgress(app.repo, UpdateProgress(null, result.message))
                        false
                    }

                    is PickResult.Ok -> {
                        val picked = result.picked
                        val current = findApp(app.repo) ?: run {
                            clearProgress(app.repo)
                            return@withContext false
                        }
                        val available = current.installedKey == null || current.installedKey != picked.assetKey
                        val marked = current.copy(
                            latestKey = picked.assetKey,
                            latestTag = picked.release.tagName,
                            updateAvailable = available,
                        )
                        commitApp(marked)
                        syncUpdateNotification(app, marked)
                        if (available && allowSilentInstall && updater.canInstallSilently()) {
                            performUpdate(marked, picked, allowPermissionRequest = false)
                        } else {
                            clearProgress(app.repo)
                        }
                        available
                    }
                }
            } finally {
                lock.unlock()
            }
        }

    // ---- User actions ----

    /**
     * Checks the latest release and, when it differs from the installed one, downloads and installs it.
     * With Shizuku (permission requested when [allowPermissionRequest] is true) the install is silent;
     * otherwise the system installer asks the user to confirm.
     */
    suspend fun updateApp(
        repo: String,
        allowPermissionRequest: Boolean = true,
        waitForLock: Boolean = false,
    ): Boolean =
        withContext(ioDispatcher) {
            val initial = findApp(repo) ?: return@withContext false
            val lock = lockFor(initial.repo)
            if (waitForLock) lock.lock() else if (!lock.tryLock()) return@withContext false
            try {
                val app = refreshOne(initial.repo) ?: return@withContext false
                if (_progress.value[app.repo]?.stage == UpdateStage.AWAITING_CONFIRMATION) {
                    return@withContext false
                }
                setProgress(app.repo, UpdateProgress(UpdateStage.CHECKING))
                when (val result = safePick(app)) {
                    is PickResult.Failed -> {
                        setProgress(app.repo, UpdateProgress(null, result.message))
                        _events.tryEmit("${app.name}: ${result.message}")
                        false
                    }

                    is PickResult.Ok -> {
                        val picked = result.picked
                        val current = findApp(app.repo) ?: run {
                            clearProgress(app.repo)
                            return@withContext false
                        }
                        val available = current.installedKey == null || current.installedKey != picked.assetKey
                        val marked = current.copy(
                            latestKey = picked.assetKey,
                            latestTag = picked.release.tagName,
                            updateAvailable = available,
                        )
                        commitApp(marked)
                        if (!available) {
                            syncUpdateNotification(app, marked)
                            clearProgress(marked.repo)
                            _events.tryEmit("${marked.name} is up to date")
                            return@withContext false
                        }
                        val outcome = performUpdate(marked, picked, allowPermissionRequest)
                        outcome !is UpdateOutcome.Failed
                    }
                }
            } finally {
                lock.unlock()
            }
        }

    /** Adds a repo by "owner/name" or GitHub URL, checks it, and installs the latest APK. */
    suspend fun addApp(input: String): Boolean = withContext(ioDispatcher) {
        val parsed = RepoInput.parse(input)
        if (parsed == null) {
            _events.tryEmit("Enter a GitHub repo as owner/name")
            return@withContext false
        }
        if (findApp(parsed) != null) {
            _events.tryEmit("$parsed is already added")
            return@withContext false
        }
        val info = try {
            github.repo(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _events.tryEmit(e.message?.takeIf { it.isNotBlank() } ?: "Could not reach GitHub")
            return@withContext false
        }
        if (info == null) {
            _events.tryEmit("Repository $parsed was not found on GitHub")
            return@withContext false
        }
        val canonical = info.fullName
        if (findApp(canonical) != null) {
            _events.tryEmit("$canonical is already added")
            return@withContext false
        }
        val added = TrackedApp(repo = canonical, name = info.name.ifBlank { canonical.substringAfter('/') })
        commitApps { it + added }
        _events.tryEmit("Added $canonical")
        updateApp(canonical, allowPermissionRequest = true)
        refreshBuildStatus()
        true
    }

    /** Returns the tracked apps as a backup file, with the GitHub token when one is given. */
    fun exportJson(githubToken: String? = null): String =
        synchronized(saveLock) { BackupJson.encode(_apps.value, githubToken) }

    /**
     * Merges apps from an exported JSON file into the tracked list. Apps that are already tracked stay as they are.
     * Newly added apps are checked against GitHub so their latest version shows up.
     * Returns the GitHub token from the file, or null when the file has none.
     */
    suspend fun syncFromJson(
        text: String,
        checkNewApps: Boolean = true,
        announce: Boolean = true,
    ): String? = withContext(ioDispatcher) {
        val backup = try {
            BackupJson.decode(text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (announce) _events.tryEmit("Could not read apps file")
            return@withContext null
        }
        val incoming = backup.apps
        val token = backup.githubToken
        val added = synchronized(saveLock) {
            val known = _apps.value.mapTo(mutableSetOf()) { it.repo.lowercase() }
            val fresh = incoming
                .filter { known.add(it.repo.lowercase()) }
                .map { app ->
                    // Ignore install keys, versions and other state from the file. Only the package
                    // name is kept, so the local package manager gives the real installed version.
                    reconcile(
                        TrackedApp(
                            repo = app.repo,
                            name = app.name.ifBlank { app.repo.substringAfter('/') },
                            packageName = app.packageName,
                        ),
                    )
                }
            if (fresh.isNotEmpty()) commitApps { it + fresh }
            fresh
        }
        if (added.isEmpty()) {
            if (announce) _events.tryEmit("No new apps in that file")
            return@withContext token
        }
        if (checkNewApps) {
            for (app in added) {
                try {
                    checkAppInternal(app.repo, allowSilentInstall = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // One failing app must not stop the other checks.
                }
            }
        }
        if (announce) {
            _events.tryEmit(if (added.size == 1) "Synced 1 app from file" else "Synced ${added.size} apps from file")
        }
        token
    }

    suspend fun removeApp(repo: String) = withContext(ioDispatcher) {
        val app = findApp(repo) ?: return@withContext
        commitApps { list -> list.filterNot { it.repo == app.repo } }
        clearProgress(app.repo)
        _activeBuilds.update { it - app.repo.lowercase() }
        _failedBuilds.update { it - app.repo.lowercase() }
        notifier.cancelUpdate(app.repo)
        notifier.cancelBuild(app.repo)
        _events.tryEmit("Removed ${app.name}")
    }

    suspend fun search(query: String): Result<List<RepoSearchResult>> = withContext(ioDispatcher) {
        try {
            val candidates = github.search(query)
            Result.success(filterReposWithApk(candidates))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Removes search candidates that have no published APK release. One extra GitHub call per candidate. */
    private suspend fun filterReposWithApk(candidates: List<RepoSearchResult>): List<RepoSearchResult> =
        coroutineScope {
            if (candidates.isEmpty()) return@coroutineScope emptyList()
            val gate = Semaphore(SEARCH_CHECK_CONCURRENCY)
            val checked = candidates.map { candidate ->
                async {
                    gate.withPermit {
                        val hasApk = try {
                            AbiSelector.pickRelease(github.releases(candidate.fullName)) != null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: GitHubException) {
                            if (e.code == 404) false else throw e
                        }
                        candidate to hasApk
                    }
                }
            }.awaitAll()
            checked.mapNotNull { (candidate, hasApk) -> candidate.takeIf { hasApk } }
        }

    // ---- Install result from the system installer ----

    suspend fun onInstallResult(repo: String?, status: Int, statusMessage: String?, meta: InstallMeta?) =
        withContext(ioDispatcher) {
            if (repo == null) return@withContext
            val app = findApp(repo) ?: return@withContext
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> {
                    val current = refreshOne(app.repo) ?: return@withContext
                    val applied = if (meta != null) {
                        applyInstalled(current, meta, current.latestKey)
                    } else {
                        clearPending(current)
                    }
                    commitApp(applied)
                    syncUpdateNotification(current, applied)
                    clearProgress(applied.repo)
                    _events.tryEmit("${applied.name} updated")
                }

                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    commitApp(clearPending(app))
                    clearProgress(app.repo)
                    _events.tryEmit("${app.name}: install cancelled")
                }

                else -> {
                    val message = statusMessage?.takeIf { it.isNotBlank() } ?: "Install failed (status $status)"
                    commitApp(clearPending(app))
                    setProgress(app.repo, UpdateProgress(null, message))
                    _events.tryEmit("${app.name}: $message")
                }
            }
            refreshBuildStatus()
        }

    // ---- Internals ----

    private suspend fun performUpdate(
        app: TrackedApp,
        picked: PickedRelease,
        allowPermissionRequest: Boolean,
    ): UpdateOutcome {
        val outcome = updater.update(
            app = app,
            assetKey = picked.assetKey,
            asset = picked.asset,
            onStage = { stage -> setProgress(app.repo, UpdateProgress(stage)) },
            allowPermissionRequest = allowPermissionRequest,
        )
        val current = findApp(app.repo) ?: run {
            clearProgress(app.repo)
            return outcome
        }
        when (outcome) {
            is UpdateOutcome.Installed -> {
                val applied = applyInstalled(current, outcome.meta, current.latestKey)
                commitApp(applied)
                syncUpdateNotification(current, applied)
                clearProgress(app.repo)
                _events.tryEmit("${applied.name} updated")
            }

            is UpdateOutcome.AlreadyCurrent -> {
                val applied = applyInstalled(current, outcome.meta, current.latestKey ?: picked.assetKey)
                commitApp(applied)
                syncUpdateNotification(current, applied)
                clearProgress(app.repo)
            }

            is UpdateOutcome.AwaitingUser -> {
                val meta = outcome.meta
                commitApp(
                    current.copy(
                        packageName = meta.packageName ?: current.packageName,
                        pendingKey = picked.assetKey,
                        pendingVersionCode = meta.versionCode,
                        pendingVersionName = meta.versionName,
                        pendingPackageName = meta.packageName,
                        pendingIconFile = meta.iconFile,
                        pendingName = meta.label,
                    ),
                )
                setProgress(app.repo, UpdateProgress(UpdateStage.AWAITING_CONFIRMATION))
            }

            is UpdateOutcome.Failed -> {
                setProgress(app.repo, UpdateProgress(null, outcome.message))
                _events.tryEmit("${current.name}: ${outcome.message}")
            }
        }
        return outcome
    }

    private suspend fun safePick(app: TrackedApp): PickResult = try {
        pickLatest(app)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PickResult.Failed(e.message?.takeIf { it.isNotBlank() } ?: "Check failed")
    }

    private suspend fun pickLatest(app: TrackedApp): PickResult {
        val releases = github.releases(app.repo)
        val release = AbiSelector.pickRelease(releases)
            ?: return PickResult.Failed("No release with an APK was found")
        val installedAbi = (app.pendingPackageName ?: app.packageName)
            ?.let { packages.installedInfo(it)?.primaryAbi }
        return when (val choice = AbiSelector.selectAsset(release.assets, packages.deviceAbis(), installedAbi)) {
            is AssetChoice.Selected -> PickResult.Ok(
                PickedRelease(release, choice.asset, "${release.id}:${choice.asset.id}"),
            )

            AssetChoice.NoApkAssets -> PickResult.Failed("No APK asset in the latest release")

            is AssetChoice.Incompatible -> PickResult.Failed("No APK for this device architecture")
        }
    }

    private fun applyInstalled(app: TrackedApp, meta: InstallMeta, latestKey: String?): TrackedApp {
        val actual = meta.packageName?.let { packages.installedInfo(it) }
        val nextLatestKey = latestKey ?: meta.assetKey
        return clearPending(app).copy(
            name = meta.label?.takeIf { it.isNotBlank() } ?: app.name,
            packageName = actual?.packageName ?: meta.packageName ?: app.packageName,
            versionName = actual?.versionName ?: meta.versionName ?: app.versionName,
            versionCode = actual?.versionCode ?: meta.versionCode ?: app.versionCode,
            iconFile = meta.iconFile ?: app.iconFile,
            installedKey = meta.assetKey,
            updateAvailable = nextLatestKey != meta.assetKey,
        )
    }

    /** Syncs one app with the package manager, then returns its latest stored copy. */
    private fun refreshOne(repo: String): TrackedApp? {
        val app = findApp(repo) ?: return null
        val next = reconcile(app)
        if (next != app) commitApp(next)
        return next
    }

    private fun reconcile(app: TrackedApp): TrackedApp {
        val pkg = app.pendingPackageName ?: app.packageName ?: return app
        val info = packages.installedInfo(pkg)
        if (info == null) {
            // Not installed (anymore): offer the latest release as a fresh install.
            return clearPending(app).copy(
                packageName = pkg,
                versionName = null,
                versionCode = null,
                installedKey = null,
                updateAvailable = app.latestKey != null,
            )
        }
        var next = app.copy(
            packageName = pkg,
            versionName = info.versionName ?: app.versionName,
            versionCode = info.versionCode,
        )
        val pendingKey = next.pendingKey
        if (pendingKey != null) {
            val pendingCode = next.pendingVersionCode ?: 0L
            next = if (info.versionCode >= pendingCode) {
                clearPending(next).copy(
                    installedKey = pendingKey,
                    iconFile = next.pendingIconFile ?: next.iconFile,
                    name = next.pendingName?.takeIf { it.isNotBlank() } ?: next.name,
                )
            } else {
                // The pending install did not happen (cancelled or failed).
                clearPending(next)
            }
        }
        return next.copy(updateAvailable = next.latestKey != null && next.latestKey != next.installedKey)
    }

    private fun clearPending(app: TrackedApp): TrackedApp = app.copy(
        pendingKey = null,
        pendingVersionCode = null,
        pendingVersionName = null,
        pendingPackageName = null,
        pendingIconFile = null,
        pendingName = null,
    )

    private fun findApp(repo: String): TrackedApp? =
        _apps.value.firstOrNull { it.repo.equals(repo, ignoreCase = true) }

    private fun commitApps(transform: (List<TrackedApp>) -> List<TrackedApp>) {
        synchronized(saveLock) {
            val next = transform(_apps.value)
            _apps.value = next
            runCatching { store.save(next) }
        }
    }

    private fun commitApp(app: TrackedApp) {
        commitApps { current -> current.map { if (it.repo.equals(app.repo, ignoreCase = true)) app else it } }
    }

    private fun setProgress(repo: String, progress: UpdateProgress) {
        _progress.update { it + (repo to progress) }
    }

    /** Announces a newly seen release once, and clears the update notification once the app is current. */
    private fun syncUpdateNotification(previous: TrackedApp, updated: TrackedApp) {
        if (updated.updateAvailable) {
            if (updated.latestKey != null && previous.latestKey != updated.latestKey) {
                notifier.notifyUpdate(updated)
            }
        } else if (previous.updateAvailable) {
            notifier.cancelUpdate(updated.repo)
        }
    }

    private fun clearProgress(repo: String) {
        _progress.update { it - repo }
    }

    private fun lockFor(repo: String): Mutex = locks.getOrPut(repo.lowercase()) { Mutex() }

    private companion object {
        const val SEARCH_CHECK_CONCURRENCY = 4
        const val BUILD_CHECK_CONCURRENCY = 4
    }
}
