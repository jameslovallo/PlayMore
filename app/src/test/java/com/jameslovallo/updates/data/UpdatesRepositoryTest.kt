package com.jameslovallo.updates.data

import android.content.pm.PackageInstaller
import com.jameslovallo.updates.FakeGitHub
import com.jameslovallo.updates.FakeNotifier
import com.jameslovallo.updates.FakePackages
import com.jameslovallo.updates.FakeUpdater
import com.jameslovallo.updates.asset
import com.jameslovallo.updates.release
import com.jameslovallo.updates.update.InstallMeta
import com.jameslovallo.updates.update.InstalledInfo
import com.jameslovallo.updates.update.UpdateOutcome
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class UpdatesRepositoryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class Fixture(
        val github: FakeGitHub,
        val packages: FakePackages,
        val updater: FakeUpdater,
        val notifier: FakeNotifier,
        val storeFile: File,
        val repository: UpdatesRepository,
    )

    private fun TestScope.fixture(initial: List<TrackedApp> = emptyList()): Fixture {
        val storeFile = File(temp.root, "apps.json")
        val store = AppStore(storeFile)
        if (initial.isNotEmpty()) store.save(initial)
        val github = FakeGitHub()
        val packages = FakePackages()
        val updater = FakeUpdater()
        val notifier = FakeNotifier()
        val repository = UpdatesRepository(store, github, updater, packages, StandardTestDispatcher(testScheduler), notifier)
        return Fixture(github, packages, updater, notifier, storeFile, repository)
    }

    /** Subscribes before any action so replayed-free SharedFlow events are captured. */
    private fun TestScope.collectEvents(repository: UpdatesRepository): MutableList<String> {
        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.events.toList(events) }
        return events
    }

    @Test
    fun addAppChecksRepoAndInstallsBestApkForDevice() = runTest {
        val f = fixture()
        f.github.repos["owner/app"] = RepoInfo("owner/app", "app")
        f.github.releasesByRepo["owner/app"] = listOf(
            release(
                100,
                "v1.0",
                asset("app-armeabi-v7a.apk", 1),
                asset("app-arm64-v8a.apk", 2),
                asset("app-x86_64.apk", 3),
            ),
        )
        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.Installed(InstallMeta(key, "com.example.app", "1.0", 10, "Example", "/icons/example.png"))
        }
        val events = collectEvents(f.repository)

        assertTrue(f.repository.addApp("https://github.com/owner/app"))
        advanceUntilIdle()

        val call = f.updater.calls.single()
        assertEquals("app-arm64-v8a.apk", call.asset.name)
        assertEquals("100:2", call.assetKey)
        assertTrue(call.allowPermissionRequest)
        val app = f.repository.apps.value.single()
        assertEquals("owner/app", app.repo)
        assertEquals("Example", app.name)
        assertEquals("com.example.app", app.packageName)
        assertEquals("1.0", app.versionName)
        assertEquals(10L, app.versionCode)
        assertEquals("/icons/example.png", app.iconFile)
        assertEquals("100:2", app.installedKey)
        assertEquals("v1.0", app.latestTag)
        assertFalse(app.updateAvailable)
        assertNull(f.repository.progress.value["owner/app"])
        assertTrue(events.contains("Added owner/app"))
        assertTrue(events.contains("Example updated"))
        assertEquals("100:2", AppStore(f.storeFile).load().single().installedKey)
    }

    @Test
    fun picksAssetForInstalledAppsBitness() = runTest {
        val initial = TrackedApp(
            repo = "owner/app",
            name = "App",
            packageName = "com.example.app",
            installedKey = "1:1",
            versionName = "1.0",
            versionCode = 10,
        )
        val f = fixture(listOf(initial))
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "armeabi-v7a")
        f.github.releasesByRepo["owner/app"] = listOf(
            release(2, "v2.0", asset("app-arm64-v8a.apk", 11), asset("app-armeabi-v7a.apk", 12)),
        )
        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.Installed(InstallMeta(key, "com.example.app", "2.0", 20, "App", null))
        }

        assertTrue(f.repository.updateApp("owner/app"))
        advanceUntilIdle()

        assertEquals("app-armeabi-v7a.apk", f.updater.calls.single().asset.name)
        assertEquals("2:12", f.repository.apps.value.single().installedKey)
    }

    @Test
    fun foregroundCheckOnlyFlagsUpdateWhenShizukuIsNotReady() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app-arm64-v8a.apk", 11)))

        f.repository.refreshAndCheck(allowSilentInstall = true)
        advanceUntilIdle()

        assertTrue(f.updater.calls.isEmpty())
        val app = f.repository.apps.value.single()
        assertTrue(app.updateAvailable)
        assertEquals("1:11", app.latestKey)
        assertEquals("v1", app.latestTag)
        assertNull(app.installedKey)
        assertTrue(f.repository.progress.value.isEmpty())
    }

    @Test
    fun backgroundUpdateInstallsSilentlyWhenShizukuIsReady() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        f.updater.silent = true
        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.Installed(InstallMeta(key, "com.example.app", "1.0", 5, "App", null))
        }

        f.repository.backgroundUpdate()
        advanceUntilIdle()

        val call = f.updater.calls.single()
        assertFalse(call.allowPermissionRequest)
        assertEquals("1:11", call.assetKey)
        val app = f.repository.apps.value.single()
        assertEquals("1:11", app.installedKey)
        assertFalse(app.updateAvailable)
        assertTrue(f.updater.cleanups >= 1)
    }

    @Test
    fun awaitingUserThenSystemSuccessUpdatesTheEntry() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    installedKey = "1:11",
                    versionName = "1.0",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v2", asset("app.apk", 21)))
        val meta = InstallMeta("2:21", "com.example.app", "2.0", 20, "Example", "/icons/ex.png")
        f.updater.outcome = { _, _, _ -> UpdateOutcome.AwaitingUser(meta) }

        assertTrue(f.repository.updateApp("owner/app"))
        advanceUntilIdle()
        var app = f.repository.apps.value.single()
        assertEquals(UpdateStage.AWAITING_CONFIRMATION, f.repository.progress.value["owner/app"]?.stage)
        assertEquals("2:21", app.pendingKey)
        assertEquals(20L, app.pendingVersionCode)
        assertTrue(app.updateAvailable)

        // A second tap while the installer is pending does nothing new.
        assertFalse(f.repository.updateApp("owner/app"))
        assertEquals(1, f.updater.calls.size)

        // The user confirmed and the system installed the APK; the result broadcast arrives.
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "2.0", 20, "arm64-v8a")
        f.repository.onInstallResult("owner/app", PackageInstaller.STATUS_SUCCESS, null, meta)
        advanceUntilIdle()

        app = f.repository.apps.value.single()
        assertEquals("2:21", app.installedKey)
        assertEquals("2.0", app.versionName)
        assertEquals(20L, app.versionCode)
        assertEquals("Example", app.name)
        assertEquals("/icons/ex.png", app.iconFile)
        assertNull(app.pendingKey)
        assertFalse(app.updateAvailable)
        assertNull(f.repository.progress.value["owner/app"])
    }

    @Test
    fun cancelledSystemInstallClearsPendingAndKeepsUpdateOffered() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    installedKey = "1:11",
                    versionName = "1.0",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v2", asset("app.apk", 21)))
        val meta = InstallMeta("2:21", "com.example.app", "2.0", 20, null, null)
        f.updater.outcome = { _, _, _ -> UpdateOutcome.AwaitingUser(meta) }

        assertTrue(f.repository.updateApp("owner/app"))
        advanceUntilIdle()
        f.repository.onInstallResult("owner/app", PackageInstaller.STATUS_FAILURE_ABORTED, "cancelled", meta)
        advanceUntilIdle()

        val app = f.repository.apps.value.single()
        assertNull(app.pendingKey)
        assertEquals("1:11", app.installedKey)
        assertTrue(app.updateAvailable)
        assertNull(f.repository.progress.value["owner/app"])
    }

    @Test
    fun failedSystemInstallShowsError() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    pendingKey = "2:21",
                    pendingVersionCode = 20,
                    pendingPackageName = "com.example.app",
                    latestKey = "2:21",
                    updateAvailable = true,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        val meta = InstallMeta("2:21", "com.example.app", "2.0", 20, null, null)
        val events = collectEvents(f.repository)

        f.repository.onInstallResult("owner/app", PackageInstaller.STATUS_FAILURE_CONFLICT, "Package conflict", meta)
        advanceUntilIdle()

        val app = f.repository.apps.value.single()
        assertNull(app.pendingKey)
        assertEquals("Package conflict", f.repository.progress.value["owner/app"]?.error)
        assertTrue(app.updateAvailable)
        assertTrue(events.any { it.contains("Package conflict") })
    }

    @Test
    fun refreshInstalledFinalizesPendingInstallAndClearsMissingApps() = runTest {
        val pending = TrackedApp(
            repo = "owner/app",
            name = "App",
            packageName = "com.example.app",
            pendingKey = "2:21",
            pendingVersionCode = 20,
            pendingVersionName = "2.0",
            pendingPackageName = "com.example.app",
            pendingIconFile = "/icons/new.png",
            pendingName = "New Name",
            latestKey = "2:21",
            updateAvailable = true,
        )
        val missing = TrackedApp(
            repo = "owner/gone",
            name = "Gone",
            packageName = "com.example.gone",
            versionName = "1.0",
            installedKey = "1:1",
            latestKey = "1:1",
            updateAvailable = false,
        )
        val f = fixture(listOf(pending, missing))
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "2.0", 20, "arm64-v8a")

        f.repository.refreshInstalled()
        advanceUntilIdle()

        val app = f.repository.apps.value.first { it.repo == "owner/app" }
        assertEquals("2:21", app.installedKey)
        assertEquals("New Name", app.name)
        assertEquals("/icons/new.png", app.iconFile)
        assertEquals("2.0", app.versionName)
        assertEquals(20L, app.versionCode)
        assertNull(app.pendingKey)
        assertFalse(app.updateAvailable)

        val gone = f.repository.apps.value.first { it.repo == "owner/gone" }
        assertNull(gone.installedKey)
        assertNull(gone.versionName)
        assertTrue(gone.updateAvailable)
        assertTrue(f.updater.calls.isEmpty())
    }

    @Test
    fun syncFromJsonIgnoresFileInstallStateAndUsesLocalPackageManager() = runTest {
        val f = fixture()
        f.packages.installed["com.example.installed"] = InstalledInfo("com.example.installed", "3.2.0", 32, "arm64-v8a")
        val text = """[
            {"repo":"owner/installed","name":"Installed","packageName":"com.example.installed",
             "versionName":"9.9.9","versionCode":999,"installedKey":"77:77",
             "latestKey":"88:88","latestTag":"v9.9.9","updateAvailable":true},
            {"repo":"owner/missing","name":"Missing","packageName":"com.example.missing",
             "versionName":"8.8.8","versionCode":888,"installedKey":"55:55","updateAvailable":true}
        ]""".trimIndent()

        f.repository.syncFromJson(text, checkNewApps = false, announce = false)
        advanceUntilIdle()

        val installed = f.repository.apps.value.first { it.repo == "owner/installed" }
        assertEquals("3.2.0", installed.versionName)
        assertEquals(32L, installed.versionCode)
        assertNull(installed.installedKey)
        assertNull(installed.latestKey)
        assertNull(installed.latestTag)
        assertFalse(installed.updateAvailable)

        val missing = f.repository.apps.value.first { it.repo == "owner/missing" }
        assertNull(missing.versionName)
        assertNull(missing.versionCode)
        assertNull(missing.installedKey)
        assertFalse(missing.updateAvailable)
    }

    @Test
    fun syncFromJsonChecksReleasesWithoutTrustingFileInstallState() = runTest {
        val f = fixture()
        f.packages.installed["com.example.installed"] = InstalledInfo("com.example.installed", "3.2.0", 32, "arm64-v8a")
        f.github.releasesByRepo["owner/installed"] = listOf(release(5, "v4.0", asset("app.apk", 51)))
        f.github.releasesByRepo["owner/missing"] = listOf(release(6, "v1.0", asset("app.apk", 61)))
        val text = """[
            {"repo":"owner/installed","name":"Installed","packageName":"com.example.installed",
             "versionName":"1.0.0","versionCode":10,"installedKey":"5:51"},
            {"repo":"owner/missing","name":"Missing","packageName":"com.example.missing",
             "versionName":"1.0.0","versionCode":10,"installedKey":"6:61"}
        ]""".trimIndent()

        f.repository.syncFromJson(text, checkNewApps = true, announce = false)
        advanceUntilIdle()

        val installed = f.repository.apps.value.first { it.repo == "owner/installed" }
        assertEquals("3.2.0", installed.versionName)
        assertEquals(32L, installed.versionCode)
        assertNull(installed.installedKey)
        assertEquals("v4.0", installed.latestTag)
        assertTrue(installed.updateAvailable)

        val missing = f.repository.apps.value.first { it.repo == "owner/missing" }
        assertNull(missing.versionName)
        assertNull(missing.versionCode)
        assertNull(missing.installedKey)
        assertEquals("v1.0", missing.latestTag)
        assertTrue(missing.updateAvailable)
        assertTrue(f.updater.calls.isEmpty())
    }

    @Test
    fun exportAndSyncJsonShareTheGithubToken() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        val exported = f.repository.exportJson("ghp_secret")
        val decoded = BackupJson.decode(exported)
        assertEquals("ghp_secret", decoded.githubToken)
        assertEquals(listOf("owner/app"), decoded.apps.map { it.repo })

        val fresh = fixture()
        val empty = UpdatesRepository(
            AppStore(File(temp.root, "empty.json")),
            fresh.github,
            fresh.updater,
            fresh.packages,
            StandardTestDispatcher(testScheduler),
        )
        val text = """{"version":1,"githubToken":"ghp_from_file","apps":[{"repo":"owner/new","name":"New"}]}"""
        assertEquals("ghp_from_file", empty.syncFromJson(text, checkNewApps = false, announce = false))
        assertEquals(listOf("owner/new"), empty.apps.value.map { it.repo })

        assertNull(
            empty.syncFromJson("""[{"repo":"owner/old","name":"Old"}]""", checkNewApps = false, announce = false),
        )
        assertTrue(empty.apps.value.any { it.repo == "owner/old" })
    }

    @Test
    fun upToDateAppIsReportedWithoutCallingTheUpdater() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    installedKey = "1:11",
                    latestKey = "1:11",
                    versionName = "1.0",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        val events = collectEvents(f.repository)

        assertFalse(f.repository.updateApp("owner/app"))
        advanceUntilIdle()

        assertTrue(f.updater.calls.isEmpty())
        assertTrue(events.any { it == "App is up to date" })
        assertNull(f.repository.progress.value["owner/app"])
    }

    @Test
    fun alreadyCurrentOutcomeMarksTheLatestAssetInstalled() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    installedKey = "0:1",
                    latestKey = "1:11",
                    updateAvailable = true,
                    versionName = "1.0",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.AlreadyCurrent(InstallMeta(key, "com.example.app", "1.0", 10, "App", null))
        }

        assertTrue(f.repository.updateApp("owner/app"))
        advanceUntilIdle()

        val app = f.repository.apps.value.single()
        assertEquals("1:11", app.installedKey)
        assertFalse(app.updateAvailable)
    }

    @Test
    fun failedCheckStoresErrorAndKeepsRunning() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.failure = GitHubException("GitHub rate limit reached. Try again later.")
        val events = collectEvents(f.repository)

        assertFalse(f.repository.updateApp("owner/app"))
        advanceUntilIdle()

        val progress = f.repository.progress.value["owner/app"]
        assertNull(progress?.stage)
        assertEquals("GitHub rate limit reached. Try again later.", progress?.error)
        assertTrue(events.any { it.contains("rate limit") })
        assertTrue(f.updater.calls.isEmpty())
    }

    @Test
    fun addRejectsInvalidAndUnknownRepos() = runTest {
        val f = fixture()
        val events = collectEvents(f.repository)

        assertFalse(f.repository.addApp("not a repo"))
        assertFalse(f.repository.addApp("owner/missing"))
        advanceUntilIdle()

        assertTrue(f.repository.apps.value.isEmpty())
        assertTrue(events.any { it.contains("owner/name") })
        assertTrue(events.any { it.contains("not found") })
    }

    @Test
    fun addRejectsDuplicates() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "Owner/App", name = "App")))
        val events = collectEvents(f.repository)

        assertFalse(f.repository.addApp("owner/app"))
        advanceUntilIdle()

        assertEquals(1, f.repository.apps.value.size)
        assertTrue(events.any { it.contains("already added") })
        assertTrue(f.updater.calls.isEmpty())
    }

    @Test
    fun removeAppDeletesItFromMemoryAndDisk() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        val events = collectEvents(f.repository)

        f.repository.removeApp("owner/app")
        advanceUntilIdle()

        assertTrue(f.repository.apps.value.isEmpty())
        assertTrue(AppStore(f.storeFile).load().isEmpty())
        assertTrue(events.contains("Removed App"))
    }

    @Test
    fun searchReturnsResultsOrFailure() = runTest {
        val f = fixture()
        f.github.failure = GitHubException("boom")
        assertEquals("boom", f.repository.search("firefox").exceptionOrNull()?.message)

        f.github.failure = null
        f.github.searchResults = listOf(RepoSearchResult("owner/app", "desc", 5))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        val result = f.repository.search("app").getOrThrow()
        assertEquals(listOf("owner/app"), result.map { it.fullName })
        assertEquals(listOf("app"), f.github.searchQueries)
    }

    @Test
    fun searchKeepsOnlyReposWithApkReleases() = runTest {
        val f = fixture()
        f.github.searchResults = listOf(
            RepoSearchResult("owner/app", "Android app", 5),
            RepoSearchResult("owner/docs", "Docs only", 7),
            RepoSearchResult("owner/empty", "No releases", 3),
            RepoSearchResult("owner/other", "Another Android app", 2),
        )
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        f.github.releasesByRepo["owner/docs"] = listOf(release(1, "v1", asset("notes.zip", 12)))
        f.github.releasesByRepo["owner/other"] = listOf(release(2, "v2", asset("other-arm64-v8a.apk", 13)))

        val result = f.repository.search("android").getOrThrow()

        assertEquals(listOf("owner/app", "owner/other"), result.map { it.fullName })
    }

    @Test
    fun refreshBuildStatusFindsRunningActionsAndDropsRemovedApps() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(repo = "owner/app", name = "App"),
                TrackedApp(repo = "owner/other", name = "Other"),
            ),
        )
        val active = ActiveBuild(startedAtMillis = 5_000L, previousDurationMillis = 2_000L)
        f.github.activeBuilds["owner/app"] = active

        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertEquals(setOf("owner/app"), f.repository.activeBuilds.value.keys)
        assertEquals(active, f.repository.activeBuilds.value["owner/app"])

        f.github.activeBuilds.clear()
        f.github.activeBuilds["owner/other"] = active
        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertEquals(setOf("owner/other"), f.repository.activeBuilds.value.keys)

        f.repository.removeApp("owner/other")
        advanceUntilIdle()
        assertTrue(f.repository.activeBuilds.value.isEmpty())
    }

    @Test
    fun finishedBuildChecksLatestReleaseForUpdate() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    versionName = "1.0",
                    installedKey = "1:10",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 10)))
        f.github.activeBuilds["owner/app"] = ActiveBuild(startedAtMillis = 5_000L)

        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertTrue(f.repository.activeBuilds.value.containsKey("owner/app"))

        f.github.activeBuilds.clear()
        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v2", asset("app.apk", 11)))
        f.repository.refreshRunningBuilds()
        advanceUntilIdle()

        assertTrue(f.repository.activeBuilds.value.isEmpty())
        val app = f.repository.apps.value.single()
        assertTrue(app.updateAvailable)
        assertEquals("v2", app.latestTag)
        assertFalse(f.repository.progress.value.containsKey("owner/app"))
    }

    @Test
    fun failedBuildIsRememberedAndClearsRunningNotification() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        val runUrl = "https://github.com/owner/app/actions/runs/1"
        f.github.activeBuilds["owner/app"] = ActiveBuild(startedAtMillis = 5_000L, runUrl = runUrl)
        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertEquals(setOf("owner/app"), f.repository.activeBuilds.value.keys)
        assertTrue(f.repository.failedBuilds.value.isEmpty())

        f.github.activeBuilds["owner/app"] = ActiveBuild(failed = true, runUrl = runUrl)
        f.repository.refreshRunningBuilds()
        advanceUntilIdle()
        assertTrue(f.repository.activeBuilds.value.isEmpty())
        assertEquals(runUrl, f.repository.failedBuilds.value["owner/app"]?.runUrl)
        assertTrue(f.notifier.cancelledBuilds.contains("owner/app"))

        // A later check with no failed run clears the failure.
        f.github.activeBuilds.clear()
        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertTrue(f.repository.failedBuilds.value.isEmpty())
    }

    @Test
    fun notifiesAboutNewUpdateAndCancelsItWhenInstalled() = runTest {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    versionName = "1.0",
                    installedKey = "1:10",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 10)))

        f.repository.refreshAndCheck(allowSilentInstall = false)
        advanceUntilIdle()
        assertTrue(f.notifier.updates.isEmpty())

        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v2", asset("app.apk", 11)))
        f.repository.refreshAndCheck(allowSilentInstall = false)
        advanceUntilIdle()
        assertEquals(listOf("owner/app"), f.notifier.updates.map { it.repo })
        assertEquals("v2", f.notifier.updates.single().latestTag)

        // Checking again without a new release does not announce it twice.
        f.repository.refreshAndCheck(allowSilentInstall = false)
        advanceUntilIdle()
        assertEquals(1, f.notifier.updates.size)

        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.Installed(InstallMeta(key, "com.example.app", "2.0", 20, "App", null))
        }
        f.repository.updateApp("owner/app")
        advanceUntilIdle()
        assertTrue(f.notifier.cancelledUpdates.contains("owner/app"))
    }

    @Test
    fun notifiesAboutRunningBuildAndCancelsWhenItFinishes() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        val active = ActiveBuild(
            startedAtMillis = 5_000L,
            previousDurationMillis = 2_000L,
            runUrl = "https://github.com/owner/app/actions/runs/1",
        )
        f.github.activeBuilds["owner/app"] = active

        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertEquals(listOf("owner/app"), f.notifier.builds.map { it.first.repo })
        assertEquals(active, f.notifier.builds.single().second)

        // A second check while the build still runs does not notify again.
        f.repository.refreshBuildStatus()
        advanceUntilIdle()
        assertEquals(1, f.notifier.builds.size)

        f.github.activeBuilds.clear()
        f.repository.refreshRunningBuilds()
        advanceUntilIdle()
        assertTrue(f.notifier.cancelledBuilds.contains("owner/app"))
    }

    @Test
    fun noCompatibleApkIsReportedAsAnError() = runTest {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.packages.abis = listOf("armeabi-v7a")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app-arm64-v8a.apk", 11)))

        assertFalse(f.repository.updateApp("owner/app"))
        advanceUntilIdle()

        assertEquals("No APK for this device architecture", f.repository.progress.value["owner/app"]?.error)
        assertTrue(f.updater.calls.isEmpty())
    }
}
