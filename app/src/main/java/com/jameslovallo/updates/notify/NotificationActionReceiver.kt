package com.jameslovallo.updates.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.jameslovallo.updates.MainActivity
import com.jameslovallo.updates.UpdatesApp
import com.jameslovallo.updates.work.NotificationUpdateWorker

/** Handles taps on notification actions: update, open action, and dismiss. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? UpdatesApp ?: return
        val repo = intent.getStringExtra(EXTRA_REPO) ?: return
        val container = app.container
        when (intent.action) {
            ACTION_UPDATE -> startUpdate(context, app, repo)
            ACTION_DISMISS_UPDATE -> container.notifier.cancelUpdate(repo)
            ACTION_DISMISS_BUILD -> container.notifier.cancelBuild(repo)
        }
    }

    private fun startUpdate(context: Context, app: UpdatesApp, repo: String) {
        if (app.container.repository.canInstallSilently()) {
            // Shizuku can install without a dialog, so the update can run fully in the background.
            val request = OneTimeWorkRequestBuilder<NotificationUpdateWorker>()
                .setInputData(workDataOf(NotificationUpdateWorker.KEY_REPO to repo))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            runCatching { WorkManager.getInstance(context).enqueue(request) }
            return
        }
        // Without Shizuku, open the app so the update can ask for Shizuku or show the system installer.
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_UPDATE_REPO, repo)
        runCatching { context.startActivity(open) }
    }

    companion object {
        const val ACTION_UPDATE = "com.jameslovallo.updates.action.NOTIFICATION_UPDATE"
        const val ACTION_DISMISS_UPDATE = "com.jameslovallo.updates.action.DISMISS_UPDATE"
        const val ACTION_DISMISS_BUILD = "com.jameslovallo.updates.action.DISMISS_BUILD"
        const val EXTRA_REPO = "updates.repo"
    }
}
