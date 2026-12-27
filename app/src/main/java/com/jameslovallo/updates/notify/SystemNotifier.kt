package com.jameslovallo.updates.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jameslovallo.updates.MainActivity
import com.jameslovallo.updates.R
import com.jameslovallo.updates.data.ActiveBuild
import com.jameslovallo.updates.data.TrackedApp
import com.jameslovallo.updates.data.UpdateNotifier

/**
 * Posts system notifications for available updates and running GitHub Actions builds. Each notification has
 * action buttons: "Update" and "Dismiss" for updates, "Open" and "Dismiss" for running builds.
 */
class SystemNotifier(context: Context) : UpdateNotifier {
    private val appContext = context.applicationContext
    private val manager = NotificationManagerCompat.from(appContext)

    init {
        val nm = appContext.getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_UPDATES,
                "Updates",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = "New releases for tracked apps" },
        )
        nm?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_BUILDS,
                "Running builds",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = "GitHub Actions builds that start for tracked apps" },
        )
    }

    override fun notifyUpdate(app: TrackedApp) {
        if (!canNotify()) return
        val id = idFor(app.repo, UPDATE_OFFSET)
        val version = app.latestTag?.removePrefix("v")?.trim()?.takeIf { it.isNotBlank() }
        val text = if (version != null) "Update available: $version" else "Update available"
        val builder = NotificationCompat.Builder(appContext, CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(app.name)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .addAction(0, "Update", actionIntent(NotificationActionReceiver.ACTION_UPDATE, app.repo, id * SLOTS + 1))
            .addAction(
                0,
                "Dismiss",
                actionIntent(NotificationActionReceiver.ACTION_DISMISS_UPDATE, app.repo, id * SLOTS + 2),
            )
        largeIcon(app)?.let { builder.setLargeIcon(it) }
        post(id, builder.build())
    }

    override fun notifyBuild(app: TrackedApp, build: ActiveBuild) {
        if (!canNotify()) return
        val id = idFor(app.repo, BUILD_OFFSET)
        val url = build.runUrl?.takeIf { it.isNotBlank() } ?: "https://github.com/${app.repo}/actions"
        val open = PendingIntent.getActivity(
            appContext,
            id * SLOTS,
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            pendingFlags(),
        )
        val builder = NotificationCompat.Builder(appContext, CHANNEL_BUILDS)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(app.name)
            .setContentText("Action is running on GitHub")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setShowWhen(build.startedAtMillis != null)
            .setWhen(build.startedAtMillis ?: System.currentTimeMillis())
            .addAction(0, "Open", open)
            .addAction(
                0,
                "Dismiss",
                actionIntent(NotificationActionReceiver.ACTION_DISMISS_BUILD, app.repo, id * SLOTS + 2),
            )
        largeIcon(app)?.let { builder.setLargeIcon(it) }
        post(id, builder.build())
    }

    override fun cancelUpdate(repo: String) {
        manager.cancel(idFor(repo, UPDATE_OFFSET))
    }

    override fun cancelBuild(repo: String) {
        manager.cancel(idFor(repo, BUILD_OFFSET))
    }

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            pendingFlags(),
        )

    private fun actionIntent(action: String, repo: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            appContext,
            requestCode,
            Intent(appContext, NotificationActionReceiver::class.java)
                .setAction(action)
                .putExtra(NotificationActionReceiver.EXTRA_REPO, repo),
            pendingFlags(),
        )

    private fun largeIcon(app: TrackedApp): Bitmap? =
        app.iconFile?.let { path -> runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }

    private fun post(id: Int, notification: Notification) {
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // The user has not granted notification permission.
        }
    }

    private fun canNotify(): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return true
    }

    private fun pendingFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun idFor(repo: String, offset: Int): Int =
        offset + (repo.lowercase().hashCode() and 0x7fffffff) % ID_SPACE

    private companion object {
        const val CHANNEL_UPDATES = "updates"
        const val CHANNEL_BUILDS = "running-builds"
        const val UPDATE_OFFSET = 10_000
        const val BUILD_OFFSET = 500_000
        const val ID_SPACE = 400_000
        const val SLOTS = 10
    }
}
