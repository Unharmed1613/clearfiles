package eu.clearfiles.app.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import eu.clearfiles.app.ClearFilesApp
import eu.clearfiles.app.MainActivity
import eu.clearfiles.app.R
import eu.clearfiles.app.core.Progress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the app alive while a copy runs. The copy itself belongs to [OperationRunner]. */
class CopyService : Service() {
    private val scope: CoroutineScope = MainScope()
    private val runner by lazy { (application as ClearFilesApp).runner }
    private var updates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) runner.cancel()
        // Android expects this after every start, even if the copy is over already.
        show(runner.progress.value)
        if (updates == null) updates = scope.launch(Dispatchers.Main) {
            while (runner.isCopying.value) {
                show(runner.progress.value)
                delay(500)
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 and newer end this kind of service after six hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        runner.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(progress: Progress?) =
        startForeground(NOTIFICATION, notification(progress), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    private fun notification(progress: Progress?): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.copy_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(
            this, 0, Intent(this, CopyService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val percent = if (progress == null || progress.bytesTotal == 0L) 0 else (progress.bytesDone * 100 / progress.bytesTotal).toInt()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_copy)
            .setContentTitle(getString(if (runner.running.value is Task.Move) R.string.move_running else R.string.copy_running))
            .setContentText(progress?.name)
            .setProgress(100, percent, progress == null)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "copy"
        private const val NOTIFICATION = 1
        private const val ACTION_CANCEL = "eu.clearfiles.app.CANCEL_COPY"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, CopyService::class.java))
            } catch (_: IllegalStateException) {
                // Not allowed right now: the copy still runs while the app is open.
            }
        }
    }
}
