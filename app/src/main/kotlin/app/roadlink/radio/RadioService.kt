package app.roadlink.radio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.roadlink.MainActivity
import app.roadlink.R
import app.roadlink.RoadLinkApp
import app.roadlink.core.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the radio running with the screen off and says so in a persistent notification. */
class RadioService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val radio get() = (application as RoadLinkApp).container.radio
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var mediaSession: MediaSession? = null
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        val text = ContextCompat.getContextForLanguage(this)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, text.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = text.getString(R.string.notif_channel_desc)
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // A tap on a notification that outlived the radio.
        if (mediaSession == null && intent?.action != null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                radio.stop()
                return START_NOT_STICKY
            }
            ACTION_TALK -> {
                radio.toggleTalk()
                return START_NOT_STICKY
            }
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION, buildNotification(radio.state.value),
                if (Build.VERSION.SDK_INT >= 30) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                } else 0,
            )
        } catch (_: RuntimeException) {
            // The system refused, for example because the app is no longer visible.
            radio.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        if (mediaSession == null) activate()
        radio.begin()
        // Restarting without a user in front of the phone must not open a microphone session.
        return START_NOT_STICKY
    }

    private fun activate() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roadlink:radio").apply { setReferenceCounted(false); acquire() }
        // Before Android 14 the low-latency lock stops working once the screen turns off.
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 34) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(mode, "roadlink:radio").apply { setReferenceCounted(false); acquire() }
        mediaSession = createHeadsetButton()
        scope.launch {
            radio.state
                .map { Shown(it.session, it.transmitting, it.listening, it.talkerName, it.channel?.name, it.language) to it }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .collect { (_, state) ->
                    if (state.session == SessionState.Offline) stopSelf(lastStart)
                    else getSystemService(NotificationManager::class.java).notify(NOTIFICATION, buildNotification(state))
                }
        }
    }

    private data class Shown(val session: SessionState, val tx: Boolean, val listening: Boolean, val talker: String?, val channel: String?, val language: String)

    /** Wired and Bluetooth headset buttons only report clicks reliably, so one click toggles talking. */
    private fun createHeadsetButton() = MediaSession(this, "ROADLINK").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                val event = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                val talk = event.keyCode in TALK_KEYS
                if (talk && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) radio.toggleTalk()
                return talk
            }
        })
        setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
                .build(),
        )
        isActive = true
    }

    private fun buildNotification(state: RadioState): Notification {
        // The service does not follow the in-app language by itself on Android 12 and older.
        val text = ContextCompat.getContextForLanguage(this)
        val channel = state.channel?.name.orEmpty()
        val line = when {
            state.transmitting -> text.getString(R.string.notif_transmitting)
            state.talkerName != null -> text.getString(R.string.notif_receiving, state.talkerName)
            state.listening -> text.getString(R.string.notif_listening)
            state.session is SessionState.Connected -> text.getString(
                R.string.notif_connected, channel,
                text.resources.getQuantityString(R.plurals.people_connected, state.session.peers, state.session.peers),
            )
            state.session == SessionState.Reconnecting -> text.getString(R.string.state_reconnecting)
            else -> text.getString(R.string.notif_searching, channel)
        }
        fun action(name: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, RadioService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(channel.ifEmpty { text.getString(R.string.app_name) })
            .setContentText(line)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .apply {
                if (state.session is SessionState.Connected) {
                    addAction(0, text.getString(if (state.transmitting) R.string.notif_stop_talk else R.string.notif_talk), action(ACTION_TALK, 1))
                }
            }
            .addAction(0, text.getString(R.string.notif_off), action(ACTION_STOP, 2))
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        radio.serviceDestroyed()
        mediaSession?.release()
        wakeLock?.release()
        wifiLock?.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "radio"
        private const val NOTIFICATION = 1
        private const val ACTION_STOP = "app.roadlink.STOP"
        private const val ACTION_TALK = "app.roadlink.TALK"
        private val TALK_KEYS = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        )

        /** False when Android does not let the app start a foreground service right now. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, RadioService::class.java))
            true
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
