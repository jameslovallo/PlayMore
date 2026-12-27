package com.jameslovallo.updates.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jameslovallo.updates.UpdatesApp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** Periodic background check. Installs silently when Shizuku permission is granted; otherwise only flags updates. */
class UpdateWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? UpdatesApp ?: return Result.success()
        return try {
            app.container.repository.backgroundUpdate()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

/** Runs one update from a notification action when Shizuku can install it without a dialog. */
class NotificationUpdateWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? UpdatesApp ?: return Result.success()
        val repo = inputData.getString(KEY_REPO) ?: return Result.success()
        return try {
            app.container.repository.updateApp(repo, allowPermissionRequest = false)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_REPO = "repo"
    }
}

object UpdateScheduler {
    private const val UNIQUE_NAME = "updates-background-check"
    private const val INTERVAL_HOURS = 6L

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        runCatching {
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
