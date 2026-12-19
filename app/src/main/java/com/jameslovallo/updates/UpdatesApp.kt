package com.jameslovallo.updates

import android.app.Application
import com.jameslovallo.updates.work.UpdateScheduler

class UpdatesApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        UpdateScheduler.schedule(this)
    }
}
