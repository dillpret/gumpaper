package app.gumpaper.app

import android.app.Application
import app.gumpaper.app.backup.Backups
import app.gumpaper.app.debug.DebugMode
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.settings.CrashLog

class GumPaperApp : Application(), Backups.Keeper {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        DebugMode.carryOn(this)
    }

    override fun backups() = AppGraph.get(this).backups
}
