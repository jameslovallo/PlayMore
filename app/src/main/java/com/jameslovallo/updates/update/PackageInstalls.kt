package com.jameslovallo.updates.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import com.jameslovallo.updates.UpdatesApp
import com.jameslovallo.updates.data.TrackedApp
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** An install result that the system installer sends back to us. */
data class InstallMeta(
    val assetKey: String,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long?,
    val label: String?,
    val iconFile: String?,
)

sealed interface InstallResult {
    /** Installed silently (Shizuku). */
    data class Success(val packageName: String?) : InstallResult

    /** The system installer session is committed; the user may still see a confirmation screen. */
    data object PendingUser : InstallResult

    data class Failed(val message: String) : InstallResult
}

/** Installs an APK: silently through Shizuku when allowed, otherwise through a PackageInstaller session. */
interface ApkInstaller {
    fun canInstallSilently(): Boolean
    suspend fun install(apk: File, app: TrackedApp, meta: InstallMeta, allowPermissionRequest: Boolean): InstallResult
}

class AndroidApkInstaller(
    context: Context,
    private val shizuku: ShizukuShell,
    private val sessions: SessionInstaller,
) : ApkInstaller {

    override fun canInstallSilently(): Boolean = shizuku.hasPermission()

    override suspend fun install(
        apk: File,
        app: TrackedApp,
        meta: InstallMeta,
        allowPermissionRequest: Boolean,
    ): InstallResult {
        if (shizuku.isRunning()) {
            var granted = shizuku.hasPermission()
            if (!granted && allowPermissionRequest) {
                granted = shizuku.requestPermission()
            }
            if (granted) {
                val result = shizuku.install(apk)
                return if (result.success) {
                    InstallResult.Success(meta.packageName)
                } else {
                    InstallResult.Failed(result.message)
                }
            }
        }
        if (!allowPermissionRequest) return InstallResult.Failed("Shizuku permission is needed for background installs")
        return sessions.commit(apk, app, meta)
    }
}

object InstallContract {
    const val ACTION_INSTALL_RESULT = "com.jameslovallo.updates.action.INSTALL_RESULT"
    const val EXTRA_REPO = "updates.repo"
    const val EXTRA_ASSET_KEY = "updates.asset_key"
    const val EXTRA_PACKAGE = "updates.package"
    const val EXTRA_VERSION_NAME = "updates.version_name"
    const val EXTRA_VERSION_CODE = "updates.version_code"
    const val EXTRA_LABEL = "updates.label"
    const val EXTRA_ICON_FILE = "updates.icon_file"

    fun toMeta(intent: Intent): InstallMeta? {
        val assetKey = intent.getStringExtra(EXTRA_ASSET_KEY) ?: return null
        val versionCode = intent.getLongExtra(EXTRA_VERSION_CODE, -1L)
        return InstallMeta(
            assetKey = assetKey,
            packageName = intent.getStringExtra(EXTRA_PACKAGE),
            versionName = intent.getStringExtra(EXTRA_VERSION_NAME),
            versionCode = if (versionCode >= 0) versionCode else null,
            label = intent.getStringExtra(EXTRA_LABEL),
            iconFile = intent.getStringExtra(EXTRA_ICON_FILE),
        )
    }
}

/**
 * Commits an APK to a PackageInstaller session. The bytes are copied into the session staging area, so the
 * caller can delete its temporary APK right after commit() returns.
 */
class SessionInstaller(context: Context) {
    private val appContext = context.applicationContext
    private val requestCodes = AtomicInteger(1000)

    fun commit(apk: File, app: TrackedApp, meta: InstallMeta): InstallResult {
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            runCatching {
                appContext.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${appContext.packageName}".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return InstallResult.Failed("Allow installs from Updates in system settings, then tap the app again.")
        }

        val installer = appContext.packageManager.packageInstaller
        var sessionId = -1
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setSize(apk.length())
            }
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output, 64 * 1024)
                        session.fsync(output)
                    }
                }
                val fillIn = Intent(appContext, InstallResultReceiver::class.java)
                    .setAction(InstallContract.ACTION_INSTALL_RESULT)
                    .putExtra(InstallContract.EXTRA_REPO, app.repo)
                    .putExtra(InstallContract.EXTRA_ASSET_KEY, meta.assetKey)
                    .putExtra(InstallContract.EXTRA_PACKAGE, meta.packageName)
                    .putExtra(InstallContract.EXTRA_VERSION_NAME, meta.versionName)
                    .putExtra(InstallContract.EXTRA_VERSION_CODE, meta.versionCode ?: -1L)
                    .putExtra(InstallContract.EXTRA_LABEL, meta.label)
                    .putExtra(InstallContract.EXTRA_ICON_FILE, meta.iconFile)
                val pending = PendingIntent.getBroadcast(
                    appContext,
                    requestCodes.incrementAndGet(),
                    fillIn,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
            }
            InstallResult.PendingUser
        } catch (t: Throwable) {
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            InstallResult.Failed(t.message?.takeIf { it.isNotBlank() } ?: "Could not start the system installer")
        }
    }
}

/** Receives the result of a system installer session. Must be registered in the manifest. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? UpdatesApp ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirm != null) {
                runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            return
        }
        val pendingResult = goAsync()
        val repository = app.container.repository
        CoroutineScope(Dispatchers.IO).launch {
            try {
                repository.onInstallResult(
                    repo = intent.getStringExtra(InstallContract.EXTRA_REPO),
                    status = status,
                    statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                    meta = InstallContract.toMeta(intent),
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
