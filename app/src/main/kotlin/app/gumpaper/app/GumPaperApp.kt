package app.gumpaper.app

import android.app.Application

class GumPaperApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
