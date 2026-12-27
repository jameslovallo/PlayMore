package com.jameslovallo.updates.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jameslovallo.updates.R
import com.jameslovallo.updates.ui.components.AppTile
import com.jameslovallo.updates.ui.components.AppTopBar
import com.jameslovallo.updates.ui.components.EmptyState
import com.jameslovallo.updates.ui.components.SearchPanel
import com.jameslovallo.updates.ui.components.SettingsSheet
import com.jameslovallo.updates.ui.theme.UpdatesTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun UpdatesRoute(viewModel: UpdatesViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }
    UpdatesScreen(
        state = state,
        onSearchOpen = viewModel::onSearchOpen,
        onSearchClose = viewModel::onSearchClose,
        onQueryChange = viewModel::onQueryChange,
        onAddRepo = viewModel::onAddRepo,
        onAppClick = viewModel::onAppClick,
        onAppLongPress = viewModel::onAppLongPress,
        onRemoveConfirmed = viewModel::onRemoveConfirmed,
        onRemoveDismissed = viewModel::onRemoveDismissed,
        onMessageShown = viewModel::onMessageShown,
        onSaveToken = viewModel::onSaveToken,
        onClearToken = viewModel::onClearToken,
        onExportApps = viewModel::exportAppsJson,
        onExportFinished = viewModel::onExportFinished,
        onSyncFileSelected = viewModel::onSyncFileSelected,
        onPullRefresh = viewModel::onPullRefresh,
    )
}

/** Stateless screen: one grid of tracked apps, or the search panel while the add icon is active. */
@Composable
fun UpdatesScreen(
    state: UpdatesUiState,
    onSearchOpen: () -> Unit,
    onSearchClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onAddRepo: (String) -> Unit,
    onAppClick: (String) -> Unit,
    onAppLongPress: (String) -> Unit,
    onRemoveConfirmed: () -> Unit,
    onRemoveDismissed: () -> Unit,
    onMessageShown: (Long) -> Unit,
    onSaveToken: (String) -> Unit,
    onClearToken: () -> Unit,
    onExportApps: () -> String,
    onExportFinished: (Boolean) -> Unit,
    onSyncFileSelected: (String) -> Unit,
    onPullRefresh: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettings by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = onExportApps()
                        val stream = context.contentResolver.openOutputStream(uri)
                            ?: error("No output stream")
                        stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    }.isSuccess
                }
                onExportFinished(ok)
            }
        }
    }
    val syncContract = remember {
        object : ActivityResultContracts.OpenDocument() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
        }
    }
    val syncLauncher = rememberLauncherForActivityResult(syncContract) { uri ->
        if (uri != null) onSyncFileSelected(uri.toString())
    }

    val density = LocalDensity.current
    val pullThresholdPx = with(density) { 72.dp.toPx() }
    val maxPullPx = pullThresholdPx * 2f
    val pullOffset = remember { mutableFloatStateOf(0f) }
    val isSyncingState = rememberUpdatedState(state.isSyncing)
    val isSearchingState = rememberUpdatedState(state.isSearching)
    val onPullRefreshState = rememberUpdatedState(onPullRefresh)
    val pullConnection = remember(pullThresholdPx, maxPullPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isSyncingState.value || isSearchingState.value) return Offset.Zero
                if (available.y < 0f && pullOffset.floatValue > 0f) {
                    val newValue = (pullOffset.floatValue + available.y).coerceAtLeast(0f)
                    val consumed = newValue - pullOffset.floatValue
                    pullOffset.floatValue = newValue
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (isSyncingState.value || isSearchingState.value) return Offset.Zero
                if (available.y <= 0f) return Offset.Zero
                pullOffset.floatValue = (pullOffset.floatValue + available.y * 0.5f).coerceAtMost(maxPullPx)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val current = pullOffset.floatValue
                if (current <= 0f) return Velocity.Zero
                val trigger = !isSyncingState.value && !isSearchingState.value && current >= pullThresholdPx
                if (trigger) onPullRefreshState.value()
                animate(
                    initialValue = current,
                    targetValue = 0f,
                    animationSpec = if (trigger) tween(180) else spring(),
                ) { value, _ -> pullOffset.floatValue = value }
                return available
            }
        }
    }
    val currentMessage = state.message
    LaunchedEffect(currentMessage?.id) {
        if (currentMessage != null) {
            snackbarHostState.showSnackbar(currentMessage.text)
            onMessageShown(currentMessage.id)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            UpdatesTopBar(
                state = state,
                onSearchClose = onSearchClose,
                onQueryChange = onQueryChange,
                onSettingsClick = { showSettings = true },
            )
        },
        floatingActionButton = {
            // Hidden while searching, so the button only opens the add flow once.
            if (!state.isSearching) {
                FloatingActionButton(onClick = onSearchOpen) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Add app by GitHub repo",
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).nestedScroll(pullConnection)) {
            when {
                state.isSearching -> SearchPanel(
                    query = state.query,
                    directRepo = state.directRepo,
                    results = state.searchResults,
                    loading = state.isSearchLoading,
                    error = state.searchError,
                    addedRepos = state.apps.map { it.repo.lowercase() }.toSet(),
                    onAdd = onAddRepo,
                )

                state.apps.isEmpty() -> EmptyState()

                else -> AppsGrid(
                    apps = state.apps,
                    onAppClick = onAppClick,
                    onAppIconClick = { app ->
                        val pkg = app.packageName
                        val intent = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
                        val opened = intent != null && runCatching { context.startActivity(intent) }.isSuccess
                        if (!opened) {
                            scope.launch { snackbarHostState.showSnackbar("Could not open ${app.name}") }
                        }
                    },
                    onAppActionClick = { app ->
                        val url = app.actionUrl ?: "https://github.com/${app.repo}/actions"
                        val opened = runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.isSuccess
                        if (!opened) {
                            scope.launch { snackbarHostState.showSnackbar("Could not open ${app.name} action") }
                        }
                    },
                    onAppLongPress = onAppLongPress,
                )
            }
        }
    }

    if (showSettings) {
        SettingsSheet(
            hasToken = state.hasGithubToken,
            onDismiss = { showSettings = false },
            onSaveToken = { token ->
                onSaveToken(token)
                showSettings = false
            },
            onClearToken = {
                onClearToken()
                showSettings = false
            },
            onExportApps = {
                showSettings = false
                exportLauncher.launch("play-more-apps.json")
            },
            onSyncApps = {
                showSettings = false
                syncLauncher.launch(arrayOf("*/*"))
            },
        )
    }

    val removeRepo = state.confirmRemove
    if (removeRepo != null) {
        val name = state.apps.firstOrNull { it.repo == removeRepo }?.name ?: removeRepo
        AlertDialog(
            onDismissRequest = onRemoveDismissed,
            title = { Text("Remove app?") },
            text = { Text("Stop tracking $name. The app stays installed on the device.") },
            confirmButton = {
                TextButton(onClick = onRemoveConfirmed) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = onRemoveDismissed) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun UpdatesTopBar(
    state: UpdatesUiState,
    onSearchClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSettingsClick: () -> Unit,
) {
    if (!state.isSearching) {
        AppTopBar(
            title = { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium) },
            actions = {
                IconButton(onClick = onSettingsClick) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Sync settings",
                        modifier = Modifier.size(24.dp),
                    )
                }
            },
        )
        return
    }

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboard?.show()
    }
    AppTopBar(
        navigationIcon = {
            IconButton(onClick = onSearchClose) {
                Icon(imageVector = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close search")
            }
        },
        // Compact pill: 48dp tall, no label space, so the bar stays small in the app bar.
        title = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.query.isEmpty()) {
                        Text(
                            text = "Search GitHub repos",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = onQueryChange,
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        singleLine = true,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    )
                }
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun AppsGrid(
    apps: List<AppTileUi>,
    onAppClick: (String) -> Unit,
    onAppIconClick: (AppTileUi) -> Unit,
    onAppActionClick: (AppTileUi) -> Unit,
    onAppLongPress: (String) -> Unit,
) {
    val configuration = LocalConfiguration.current
    LazyVerticalGrid(
        // Phones in portrait keep two columns; wider screens fit 260dp tiles, so 2 at 768dp and 3 at 1024dp.
        columns = if (configuration.screenWidthDp < 600) {
            GridCells.Fixed(2)
        } else {
            GridCells.Adaptive(minSize = 260.dp)
        },
        modifier = Modifier.fillMaxSize(),
        // Extra bottom space keeps the last row clear of the add button.
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 80.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items = apps, key = { it.repo }) { app ->
            AppTile(
                tile = app,
                onClick = { onAppClick(app.repo) },
                onIconClick = { onAppIconClick(app) },
                onOpenAction = { onAppActionClick(app) },
                onLongClick = { onAppLongPress(app.repo) },
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 380, heightDp = 640)
@Composable
private fun UpdatesScreenPreview() {
    UpdatesTheme {
        UpdatesScreen(
            state = UpdatesUiState(
                apps = listOf(
                    AppTileUi(
                        repo = "owner/one",
                        name = "Example App",
                        version = "2.4.1",
                        nextVersion = "2.5.0",
                        updateAvailable = true,
                    ),
                    AppTileUi(repo = "owner/two", name = "Another App", version = "1.0.0"),
                    AppTileUi(
                        repo = "owner/three",
                        name = "Third App",
                        version = "",
                        installed = false,
                        updateAvailable = true,
                    ),
                ),
            ),
            onSearchOpen = {},
            onSearchClose = {},
            onQueryChange = {},
            onAddRepo = {},
            onAppClick = {},
            onAppLongPress = {},
            onRemoveConfirmed = {},
            onRemoveDismissed = {},
            onMessageShown = {},
            onSaveToken = {},
            onClearToken = {},
            onExportApps = { "[]" },
            onExportFinished = {},
            onSyncFileSelected = {},
            onPullRefresh = {},
        )
    }
}
