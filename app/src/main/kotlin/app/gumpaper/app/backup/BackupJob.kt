package app.gumpaper.app.backup

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import app.gumpaper.app.AppGraph

/** Android's wake-up call for the daily backup, and for finishing one that was cut short (BACKUP-03). */
class BackupJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // Data from a newer GumPaper, for one, is not opened (ENG-05), and so not backed up either.
        val backups = try { AppGraph.get(this).backups } catch (e: Exception) { Log.w("GumPaper", "no daily backup", e); return false }
        if (!backups.due(params.jobId)) return false
        return backups.backUp(byHand = false) { again -> jobFinished(params, again) }
    }

    /** Android wants its time back: what is sent stays sent, and the rest goes later. */
    override fun onStopJob(params: JobParameters): Boolean {
        AppGraph.get(this).backups.stop()
        return true
    }
}
