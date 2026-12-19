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
        val repository = (application as UpdatesApp).container.repository
        setContent {
            UpdatesTheme {
                val viewModel: UpdatesViewModel = viewModel(factory = UpdatesViewModel.factory(repository))
                UpdatesRoute(viewModel)
            }
        }
    }
}
