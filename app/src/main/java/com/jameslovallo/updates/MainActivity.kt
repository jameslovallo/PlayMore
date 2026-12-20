package com.jameslovallo.updates

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jameslovallo.updates.ui.UpdatesRoute
import com.jameslovallo.updates.ui.UpdatesViewModel
import com.jameslovallo.updates.ui.theme.UpdatesTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as UpdatesApp).container
        setContent {
            UpdatesTheme {
                val viewModel: UpdatesViewModel = viewModel(
                    factory = UpdatesViewModel.factory(container.repository, container.githubAuth, container.syncFileStore),
                )
                UpdatesRoute(viewModel)
            }
        }
    }
}
