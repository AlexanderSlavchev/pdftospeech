package bg.pdftospeech

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps long work going while the app is not on screen or the phone is locked: recognizing the text of
 * a scanned book and saving a chapter as sound. Shows how far the work is in a notification.
 */
class WorkService : Service() {
    private val scope = MainScope()
    private lateinit var reader: ReaderController
    private lateinit var notifications: NotificationManager

    private data class Work(val title: String, val text: String, val done: Int, val total: Int)

    override fun onCreate() {
        super.onCreate()
        reader = (application as ReaderApp).reader
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Работа във фонов режим", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        scope.launch {
            combine(reader.state, reader.export) { state, export -> work(state, export) }.distinctUntilChanged().collect { show(it) }
        }
    }

    private fun work(state: ReaderState, export: ExportState?): Work? = when {
        export != null && !export.finished && export.error == null ->
            Work("Запис на звук: ${export.title}", "${export.done} от ${export.total} изречения", export.done, export.total)
        state.book != null && (state.recognizing || state.loading && state.loadStage == LoadStage.RECOGNIZING) ->
            Work("Разпознаване на текста: ${state.book.title}", "${state.loadPage} от ${state.loadTotal} страници", state.loadPage, state.loadTotal)
        else -> null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val now = work(reader.state.value, reader.export.value)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(now ?: Work("Четец", "", 0, 0)), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: Exception) {
            // Refused by the system: the work still goes on while the app stays open.
        }
        if (now == null) show(null)
        return START_NOT_STICKY
    }

    private fun show(work: Work?) {
        if (work == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            notifications.notify(NOTIFICATION_ID, notification(work))
        }
    }

    private fun notification(work: Work): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(work.title)
            .setContentText(work.text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(work.total, work.done, work.total == 0)
            .build()
    }

    /** The system ends this kind of service after some hours; the work that is left goes on when the app is opened. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "work"
        private const val NOTIFICATION_ID = 2

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
            } catch (e: Exception) {
                // Not allowed from the background; the work goes on while the app is open.
            }
        }
    }
}
