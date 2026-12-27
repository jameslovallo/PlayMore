package com.jameslovallo.updates.data

/**
 * System notifications for new updates and running builds. Kept behind an interface so the repository can
 * be unit tested without Android notification classes.
 */
interface UpdateNotifier {
    fun notifyUpdate(app: TrackedApp)
    fun notifyBuild(app: TrackedApp, build: ActiveBuild)
    fun cancelUpdate(repo: String)
    fun cancelBuild(repo: String)
}

object NoOpNotifier : UpdateNotifier {
    override fun notifyUpdate(app: TrackedApp) = Unit
    override fun notifyBuild(app: TrackedApp, build: ActiveBuild) = Unit
    override fun cancelUpdate(repo: String) = Unit
    override fun cancelBuild(repo: String) = Unit
}
