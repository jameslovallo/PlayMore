package com.jameslovallo.updates

import android.content.Context
import com.jameslovallo.updates.data.AppStore
import com.jameslovallo.updates.data.GitHubApi
import com.jameslovallo.updates.data.GitHubAuth
import com.jameslovallo.updates.data.GitHubClient
import com.jameslovallo.updates.data.SharedPreferencesGitHubAuth
import com.jameslovallo.updates.data.SharedPreferencesSyncFileStore
import com.jameslovallo.updates.data.SyncFileStore
import com.jameslovallo.updates.data.UpdatesRepository
import com.jameslovallo.updates.data.UrlConnectionHttpEngine
import com.jameslovallo.updates.notify.SystemNotifier
import com.jameslovallo.updates.update.AndroidApkInstaller
import com.jameslovallo.updates.update.AndroidIconStore
import com.jameslovallo.updates.update.AndroidPackageInspector
import com.jameslovallo.updates.update.SessionInstaller
import com.jameslovallo.updates.update.ShizukuShell
import com.jameslovallo.updates.update.UpdateEngine
import java.io.File

/** Manual dependency graph. The app is small enough that a DI framework would add more code than it saves. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val workDir = File(appContext.cacheDir, "updates-tmp")

    private val http = UrlConnectionHttpEngine()
    val githubAuth: GitHubAuth = SharedPreferencesGitHubAuth(appContext)
    val syncFileStore: SyncFileStore = SharedPreferencesSyncFileStore(appContext)
    val github: GitHubApi = GitHubClient(http) { githubAuth.token() }
    val notifier: SystemNotifier = SystemNotifier(appContext)
    private val packages = AndroidPackageInspector(appContext)
    private val installer = AndroidApkInstaller(appContext, ShizukuShell(), SessionInstaller(appContext))
    private val updater = UpdateEngine(
        http = http,
        workDir = workDir,
        packages = packages,
        installer = installer,
        iconStore = AndroidIconStore(appContext),
    )
    val repository = UpdatesRepository(
        store = AppStore(File(appContext.filesDir, "apps.json")),
        github = github,
        updater = updater,
        packages = packages,
        notifier = notifier,
    )

    init {
        updater.cleanup()
    }
}
