package com.jameslovallo.updates

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jameslovallo.updates.ui.UpdatesRoute
import com.jameslovallo.updates.ui.UpdatesViewModel
import com.jameslovallo.updates.ui.theme.UpdatesTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val pendingUpdate = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingUpdate.value = intent?.getStringExtra(EXTRA_UPDATE_REPO)
        val container = (application as UpdatesApp).container
        setContent {
            UpdatesTheme {
                val viewModel: UpdatesViewModel = viewModel(
                    factory = UpdatesViewModel.factory(container.repository, container.githubAuth, container.syncFileStore),
                )
                val updateRepo by pendingUpdate.collectAsState()
                LaunchedEffect(updateRepo) {
                    val repo = updateRepo ?: return@LaunchedEffect
                    pendingUpdate.value = null
                    viewModel.onUpdateRequest(repo)
                }
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { }
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                UpdatesRoute(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingUpdate.value = intent.getStringExtra(EXTRA_UPDATE_REPO)
    }

    companion object {
        const val EXTRA_UPDATE_REPO = "updates.update_repo"
    }
}
