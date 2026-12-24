package eu.clearfiles.app.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import eu.clearfiles.app.ClearFilesApp
import eu.clearfiles.app.ui.hasFileAccess
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Removes expired items from the trash once a day, also when the app is not opened. */
class PurgeJob : JobService() {
    private val scope = MainScope()

    override fun onStartJob(params: JobParameters): Boolean {
        if (!hasFileAccess()) return false
        scope.launch {
            val app = application as ClearFilesApp
            app.volumeWatcher.hasRead.first { it }
            val purged = app.runner.purgeExpired()
            jobFinished(params, !purged)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            // Scheduling again would restart the 24 hours every time the app is opened.
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(ID, ComponentName(context, PurgeJob::class.java))
                    .setPeriodic(TimeUnit.HOURS.toMillis(24))
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
