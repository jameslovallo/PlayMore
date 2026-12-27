package com.jameslovallo.updates.ui

import com.jameslovallo.updates.FakeGitHub
import com.jameslovallo.updates.FakeGitHubAuth
import com.jameslovallo.updates.FakePackages
import com.jameslovallo.updates.FakeSyncFileStore
import com.jameslovallo.updates.FakeUpdater
import com.jameslovallo.updates.asset
import com.jameslovallo.updates.data.ActiveBuild
import com.jameslovallo.updates.data.AppStore
import com.jameslovallo.updates.data.GitHubException
import com.jameslovallo.updates.data.RepoInfo
import com.jameslovallo.updates.data.RepoSearchResult
import com.jameslovallo.updates.data.TrackedApp
import com.jameslovallo.updates.data.UpdatesRepository
import com.jameslovallo.updates.release
import com.jameslovallo.updates.update.InstallMeta
import com.jameslovallo.updates.update.InstalledInfo
import com.jameslovallo.updates.update.UpdateOutcome
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class UpdatesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val temp = TemporaryFolder()

    private var storeCounter = 0

    private class Fixture(
        val github: FakeGitHub,
        val packages: FakePackages,
        val updater: FakeUpdater,
        val auth: FakeGitHubAuth,
        val syncFileStore: FakeSyncFileStore,
        val repository: UpdatesRepository,
        val viewModel: UpdatesViewModel,
    )

    private fun TestScope.fixture(
        initial: List<TrackedApp> = emptyList(),
        buildPollMillis: Long = 0L,
    ): Fixture {
        val store = AppStore(File(temp.root, "apps-${storeCounter++}.json"))
        if (initial.isNotEmpty()) store.save(initial)
        val github = FakeGitHub()
        val packages = FakePackages()
        val updater = FakeUpdater()
        val auth = FakeGitHubAuth()
        val syncFileStore = FakeSyncFileStore()
        val repository = UpdatesRepository(store, github, updater, packages, StandardTestDispatcher(testScheduler))
        val noIcons = object : IconLoader {
            override fun load(path: String) = null
        }
        val viewModel = UpdatesViewModel(
            repository,
            noIcons,
            auth,
            syncFileStore,
            StandardTestDispatcher(testScheduler),
            buildPollMillis,
        )
        return Fixture(github, packages, updater, auth, syncFileStore, repository, viewModel)
    }

    /** uiState uses WhileSubscribed, so a collector keeps the state hot for the length of the test. */
    private fun TestScope.collectState(viewModel: UpdatesViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect { } }
    }

    private fun withMain(block: suspend TestScope.() -> Unit) = runTest { block() }

    @Test
    fun showsStoredAppsChecksOnStartAndFlagsUpdatesWithoutShizuku() = withMain {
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
        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v2", asset("app.apk", 11)))

        collectState(f.viewModel)
        advanceUntilIdle()

        val tile = f.viewModel.uiState.value.apps.single()
        assertEquals("App", tile.name)
        assertEquals("owner", tile.author)
        assertEquals("1.0", tile.version)
        assertEquals("2", tile.nextVersion)
        assertTrue(tile.updateAvailable)
        assertNull(tile.stage)
        assertNull(tile.error)
        assertTrue("no silent install without Shizuku", f.updater.calls.isEmpty())
    }

    @Test
    fun tileWithSameVersionAsLatestReleaseDoesNotShowAnUpdate() = withMain {
        val f = fixture(
            listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    versionName = "1.0",
                    versionCode = 10,
                ),
            ),
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v1.0", asset("app.apk", 11)))

        collectState(f.viewModel)
        advanceUntilIdle()

        val tile = f.viewModel.uiState.value.apps.single()
        assertEquals("1.0", tile.version)
        assertNull(tile.nextVersion)
        assertFalse(tile.updateAvailable)
    }

    @Test
    fun appWithoutInstalledVersionHasNoVersionAndIsNotInstalled() = withMain {
        val f = fixture(listOf(TrackedApp(repo = "owner/new", name = "New App")))
        f.github.releasesByRepo["owner/new"] = emptyList()

        collectState(f.viewModel)
        advanceUntilIdle()

        val tile = f.viewModel.uiState.value.apps.single()
        assertEquals("", tile.version)
        assertFalse(tile.installed)
        assertEquals("No release with an APK was found", tile.error)
    }

    @Test
    fun startupSyncsTheSelectedFileAndChecksTheApps() = withMain {
        val f = fixture()
        f.syncFileStore.uri = "content://test/apps.json"
        f.syncFileStore.content = """[{"repo":"owner/fromfile","name":"From File","packageName":"com.example.fromfile","versionName":"0.1","versionCode":1,"installedKey":"1:9"}]"""
        f.packages.installed["com.example.fromfile"] = InstalledInfo("com.example.fromfile", "1.2.3", 12, "arm64-v8a")
        f.github.repos["owner/fromfile"] = RepoInfo("owner/fromfile", "From File")
        f.github.releasesByRepo["owner/fromfile"] = listOf(release(1, "v1", asset("app.apk", 11)))

        collectState(f.viewModel)
        advanceUntilIdle()

        assertTrue(f.repository.apps.value.any { it.repo == "owner/fromfile" })
        assertTrue(f.syncFileStore.writes >= 1)
        assertFalse(f.viewModel.uiState.value.isSyncing)
        val tile = f.viewModel.uiState.value.apps.single { it.repo == "owner/fromfile" }
        assertEquals("1.2.3", tile.version)
        assertTrue(tile.installed)
        assertEquals("1", tile.nextVersion)
    }

    @Test
    fun syncFileSharesTokenAndExportIncludesIt() = withMain {
        val f = fixture()
        f.syncFileStore.uri = "content://test/apps.json"
        f.syncFileStore.content =
            """{"version":1,"githubToken":"ghp_from_file","apps":[{"repo":"owner/fromfile","name":"From File","packageName":"com.example.fromfile"}]}"""

        collectState(f.viewModel)
        advanceUntilIdle()

        assertEquals("ghp_from_file", f.auth.token())
        assertTrue(f.auth.hasToken.value)
        assertTrue(f.syncFileStore.content.orEmpty().contains("ghp_from_file"))
        assertTrue(f.viewModel.exportAppsJson().contains("ghp_from_file"))
    }

    @Test
    fun searchDebouncesQueriesAndShowsDirectRepoAddRow() = withMain {
        val f = fixture()
        f.github.searchResults = listOf(RepoSearchResult("owner/firefox", "A browser", 10))
        f.github.releasesByRepo["owner/firefox"] = listOf(release(1, "v1", asset("app.apk", 11)))
        collectState(f.viewModel)
        advanceUntilIdle()

        f.viewModel.onSearchOpen()
        advanceUntilIdle()
        assertTrue(f.viewModel.uiState.value.isSearching)

        f.viewModel.onQueryChange("fire")
        advanceTimeBy(200)
        runCurrent()
        assertTrue("search must wait for the debounce", f.github.searchQueries.isEmpty())

        f.viewModel.onQueryChange("firefox")
        advanceTimeBy(450)
        advanceUntilIdle()

        var state = f.viewModel.uiState.value
        assertNull(state.directRepo)
        assertFalse(state.isSearchLoading)
        assertEquals(listOf("owner/firefox"), state.searchResults.map { it.fullName })
        assertEquals(listOf("firefox"), f.github.searchQueries)

        f.viewModel.onQueryChange("owner/tool")
        advanceUntilIdle()
        state = f.viewModel.uiState.value
        assertEquals("owner/tool", state.directRepo)
        assertTrue(state.searchResults.isEmpty())
        advanceTimeBy(450)
        advanceUntilIdle()
        assertEquals("direct repo input must not call the search API", listOf("firefox"), f.github.searchQueries)

        f.viewModel.onQueryChange("")
        advanceUntilIdle()
        state = f.viewModel.uiState.value
        assertNull(state.directRepo)
        assertTrue(state.searchResults.isEmpty())
    }

    @Test
    fun searchErrorIsShownInThePanel() = withMain {
        val f = fixture()
        f.github.failure = GitHubException("GitHub rate limit reached. Try again later.")
        collectState(f.viewModel)
        advanceUntilIdle()

        f.viewModel.onSearchOpen()
        f.viewModel.onQueryChange("firefox")
        advanceTimeBy(450)
        advanceUntilIdle()

        val state = f.viewModel.uiState.value
        assertEquals("GitHub rate limit reached. Try again later.", state.searchError)
        assertFalse(state.isSearchLoading)
        assertTrue(state.searchResults.isEmpty())
    }

    @Test
    fun addingRepoClosesSearchShowsTilesAndMessages() = withMain {
        val f = fixture()
        f.github.repos["owner/app"] = RepoInfo("owner/app", "app")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.Installed(InstallMeta(key, "com.example.app", "1.0", 5, "Example", null))
        }
        collectState(f.viewModel)
        advanceUntilIdle()

        f.viewModel.onSearchOpen()
        f.viewModel.onQueryChange("https://github.com/owner/app")
        advanceUntilIdle()
        assertEquals("owner/app", f.viewModel.uiState.value.directRepo)

        f.viewModel.onAddRepo("owner/app")
        advanceUntilIdle()

        var state = f.viewModel.uiState.value
        assertFalse(state.isSearching)
        assertEquals("", state.query)
        assertEquals(listOf("Example"), state.apps.map { it.name })
        assertEquals("1.0", state.apps.single().version)
        assertFalse(state.apps.single().updateAvailable)
        val message = state.message
        assertNotNull(message)
        assertTrue(message!!.text.contains("updated"))

        f.viewModel.onMessageShown(message.id)
        advanceUntilIdle()
        assertNull(f.viewModel.uiState.value.message)
    }

    @Test
    fun longPressAsksForRemovalConfirmationAndRemovesOnConfirm() = withMain {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        collectState(f.viewModel)
        advanceUntilIdle()

        f.viewModel.onAppLongPress("owner/app")
        advanceUntilIdle()
        assertEquals("owner/app", f.viewModel.uiState.value.confirmRemove)

        f.viewModel.onRemoveDismissed()
        advanceUntilIdle()
        assertNull(f.viewModel.uiState.value.confirmRemove)
        assertTrue(f.viewModel.uiState.value.apps.isNotEmpty())

        f.viewModel.onAppLongPress("owner/app")
        advanceUntilIdle()
        f.viewModel.onRemoveConfirmed()
        advanceUntilIdle()

        var state = f.viewModel.uiState.value
        assertTrue(state.apps.isEmpty())
        assertNull(state.confirmRemove)

        val messageId = state.message?.id
        assertNotNull(messageId)
        f.viewModel.onMessageShown(messageId!!)
        advanceUntilIdle()
        assertNull(f.viewModel.uiState.value.message)
    }

    @Test
    fun tappingTileRunsUpdateAndShowsProgressFromRepository() = withMain {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        f.updater.outcome = { _, key, _ ->
            UpdateOutcome.Installed(InstallMeta(key, "com.example.app", "1.0", 5, "App", null))
        }
        collectState(f.viewModel)
        advanceUntilIdle()
        assertTrue(f.viewModel.uiState.value.apps.single().updateAvailable)

        f.viewModel.onAppClick("owner/app")
        advanceUntilIdle()

        assertEquals(1, f.updater.calls.size)
        assertTrue(f.updater.calls.single().allowPermissionRequest)
        val tile = f.viewModel.uiState.value.apps.single()
        assertEquals("1.0", tile.version)
        assertFalse(tile.updateAvailable)
        assertNull(tile.stage)
    }

    @Test
    fun savingAndClearingGitHubTokenUpdatesStateAndAuth() = withMain {
        val f = fixture()
        collectState(f.viewModel)
        advanceUntilIdle()
        assertFalse(f.viewModel.uiState.value.hasGithubToken)

        f.viewModel.onSaveToken("  ghp_secret  ")
        advanceUntilIdle()

        assertEquals("ghp_secret", f.auth.token())
        var state = f.viewModel.uiState.value
        assertTrue(state.hasGithubToken)
        assertEquals("GitHub token saved", state.message?.text)

        f.viewModel.onMessageShown(state.message!!.id)
        advanceUntilIdle()
        f.viewModel.onClearToken()
        advanceUntilIdle()

        assertNull(f.auth.token())
        state = f.viewModel.uiState.value
        assertFalse(state.hasGithubToken)
        assertEquals("GitHub token removed", state.message?.text)
    }

    @Test
    fun homepageShowsBuildInProgressFromRunningWorkflow() = withMain {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        f.github.activeBuilds["owner/app"] = ActiveBuild(startedAtMillis = 10_000L, previousDurationMillis = 5_000L)
        collectState(f.viewModel)
        advanceUntilIdle()

        f.viewModel.onResume()
        advanceUntilIdle()
        var tile = f.viewModel.uiState.value.apps.single()
        assertTrue(tile.buildInProgress)
        assertEquals(10_000L, tile.buildStartedAtMillis)
        assertEquals(5_000L, tile.previousBuildDurationMillis)

        f.github.activeBuilds.clear()
        f.viewModel.onResume()
        advanceUntilIdle()
        tile = f.viewModel.uiState.value.apps.single()
        assertFalse(tile.buildInProgress)
        assertNull(tile.buildStartedAtMillis)
        assertNull(tile.previousBuildDurationMillis)
    }

    @Test
    fun failedActionShowsOnTileWithRunLink() = withMain {
        val f = fixture(listOf(TrackedApp(repo = "owner/app", name = "App")))
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 11)))
        collectState(f.viewModel)
        advanceUntilIdle()

        f.github.activeBuilds["owner/app"] = ActiveBuild(
            failed = true,
            runUrl = "https://github.com/owner/app/actions/runs/9",
        )
        f.viewModel.onResume()
        advanceUntilIdle()

        val tile = f.viewModel.uiState.value.apps.single()
        assertFalse(tile.buildInProgress)
        assertTrue(tile.buildFailed)
        assertEquals("https://github.com/owner/app/actions/runs/9", tile.actionUrl)
    }

    @Test
    fun finishedActionShowsUpdateAfterPolling() = withMain {
        val f = fixture(
            initial = listOf(
                TrackedApp(
                    repo = "owner/app",
                    name = "App",
                    packageName = "com.example.app",
                    versionName = "1.0",
                    installedKey = "1:10",
                    versionCode = 10,
                ),
            ),
            buildPollMillis = 1_000L,
        )
        f.packages.installed["com.example.app"] = InstalledInfo("com.example.app", "1.0", 10, "arm64-v8a")
        f.github.releasesByRepo["owner/app"] = listOf(release(1, "v1", asset("app.apk", 10)))
        collectState(f.viewModel)
        advanceUntilIdle()
        assertFalse(f.viewModel.uiState.value.apps.single().updateAvailable)

        f.github.activeBuilds["owner/app"] = ActiveBuild(startedAtMillis = 10_000L)
        f.viewModel.onResume()
        runCurrent()
        assertTrue(f.viewModel.uiState.value.apps.single().buildInProgress)

        f.github.activeBuilds.clear()
        f.github.releasesByRepo["owner/app"] = listOf(release(2, "v2", asset("app.apk", 11)))
        advanceTimeBy(1_000L)
        runCurrent()

        val tile = f.viewModel.uiState.value.apps.single()
        assertFalse(tile.buildInProgress)
        assertTrue(tile.updateAvailable)
    }
}
