package app.gumpaper.app.backup

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log

/** Android's wake-up call for the daily backup, and for trying again after one that did not work (BACKUP-03). */
class BackupJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // Data from a newer GumPaper, for one, is not opened (ENG-05), and so not backed up either.
        val backups = try { (application as Backups.Keeper).backups() } catch (e: Exception) { Log.w("GumPaper", "no daily backup", e); return false }
        if (!backups.due(params.jobId)) return false
        return backups.backUpDaily(byHand = false) { again -> jobFinished(params, again) }
    }

    /** Android wants its time back: the backup is made later. */
    override fun onStopJob(params: JobParameters): Boolean {
        (application as Backups.Keeper).backups().stop()
        return true
    }
}
