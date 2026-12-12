package bg.pdftospeech

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps reading alive while the app is not on screen and shows the controls for it: a notification
 * with 30 seconds back / previous / pause / next, the lock-screen player, and the buttons of headphones.
 */
class PlaybackService : Service() {
    private val scope = MainScope()
    private lateinit var reader: ReaderController
    private lateinit var session: MediaSession
    private lateinit var notifications: NotificationManager

    /** Headphones unplugged or a Bluetooth speaker gone: do not go on through the phone's speaker. */
    private val becomingNoisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            reader.pause()
        }
    }

    private data class Shown(val title: String?, val playing: Boolean)

    override fun onCreate() {
        super.onCreate()
        reader = (application as ReaderApp).reader
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Четене на глас", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        session = MediaSession(this, "Четец").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = reader.play()
                override fun onPause() = reader.pause()
                override fun onStop() = reader.pause()
                override fun onSkipToNext() = reader.step(1)
                // On headphones "previous" is the way to hear again what was just missed.
                override fun onSkipToPrevious() = reader.skipSeconds(-30)
                override fun onRewind() = reader.skipSeconds(-30)
                override fun onFastForward() = reader.skipSeconds(30)
            })
            isActive = true
        }
        registerReceiver(becomingNoisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        scope.launch {
            reader.state.map { Shown(it.book?.title, it.playing) }.distinctUntilChanged().collect { show(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> reader.togglePlay()
            ACTION_NEXT -> reader.step(1)
            ACTION_PREVIOUS -> reader.step(-1)
            ACTION_REWIND -> reader.skipSeconds(-30)
        }
        val now = reader.state.value.let { Shown(it.book?.title, it.playing) }
        if (intent?.action == null) {
            // Started as a foreground service: it must show its notification at once, whatever happens next.
            try {
                ServiceCompat.startForeground(
                    this, NOTIFICATION_ID, notification(now.copy(title = now.title ?: "Четец")),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } catch (e: Exception) {
                // Refused by the system; show() below falls back to a plain notification.
            }
        }
        show(now)
        return START_NOT_STICKY
    }

    private fun show(shown: Shown) {
        if (shown.title == null) { // the book was closed
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifications.cancel(NOTIFICATION_ID)
            stopSelf()
            return
        }
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, shown.title).build())
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD
                )
                .setState(
                    if (shown.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    1f,
                )
                .build()
        )
        val notification = notification(shown)
        if (shown.playing) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } catch (e: Exception) {
                // The system may refuse a foreground start from the background; reading itself goes on.
                notifications.notify(NOTIFICATION_ID, notification)
            }
        } else {
            // Paused: the notification stays so reading can be resumed from it, but may be swiped away.
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            notifications.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun notification(shown: Shown): Notification {
        fun action(icon: Int, label: String, action: String, requestCode: Int): Notification.Action {
            val intent = PendingIntent.getService(
                this, requestCode, Intent(this, PlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Action.Builder(Icon.createWithResource(this, icon), label, intent).build()
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(shown.title)
            .setContentText(if (shown.playing) "Чете се на глас" else "На пауза")
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(shown.playing)
            .setOnlyAlertOnce(true)
            .addAction(action(android.R.drawable.ic_media_rew, "30 секунди назад", ACTION_REWIND, 4))
            .addAction(action(android.R.drawable.ic_media_previous, "Предишно изречение", ACTION_PREVIOUS, 1))
            .addAction(
                if (shown.playing) action(android.R.drawable.ic_media_pause, "Пауза", ACTION_TOGGLE, 2)
                else action(android.R.drawable.ic_media_play, "Слушай", ACTION_TOGGLE, 2)
            )
            .addAction(action(android.R.drawable.ic_media_next, "Следващо изречение", ACTION_NEXT, 3))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 2, 3))
            .build()
    }

    /** The app was swiped away from the recent apps list. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        reader.pause()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        notifications.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    override fun onDestroy() {
        unregisterReceiver(becomingNoisy)
        scope.cancel()
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE = "bg.pdftospeech.TOGGLE"
        private const val ACTION_NEXT = "bg.pdftospeech.NEXT"
        private const val ACTION_PREVIOUS = "bg.pdftospeech.PREVIOUS"
        private const val ACTION_REWIND = "bg.pdftospeech.REWIND"

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
            } catch (e: Exception) {
                // Not allowed from the background on some versions; reading still works while the app is open.
            }
        }
    }
}
