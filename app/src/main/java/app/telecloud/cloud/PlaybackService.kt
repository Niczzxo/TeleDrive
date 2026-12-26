package app.telecloud.cloud

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.util.Rational
import androidx.core.content.ContextCompat

/**
 * A player that wants background playback controls: the music player
 * always, and the video player while "Keep playing video audio in
 * background" is on. The player object itself stays where it already
 * lives (MusicController, the video screen); this interface is only the
 * bridge to the notification, lock screen and headset controls.
 */
interface PlaybackClient {
    val playbackTitle: String
    val playbackSubtitle: String
    val playbackIsPlaying: Boolean
    val playbackPositionMs: Long
    val playbackDurationMs: Long
    val playbackHasNext: Boolean
    val playbackHasPrevious: Boolean
    fun playbackPlay()
    fun playbackPause()
    fun playbackNext()
    fun playbackPrevious()
    fun playbackSeekTo(positionMs: Long)
    /** Stop playback and release the player; called from the notification. */
    fun playbackStop()
    /** Lower volume while another app plays a short sound, restore after. */
    fun playbackSetDucked(ducked: Boolean)
}

/**
 * Holds the one active [PlaybackClient] and keeps [PlaybackService]
 * running while it is registered. Registering a second client replaces
 * the first, so starting music takes the controls over from a background
 * video and the other way round.
 */
object PlaybackHub {
    @Volatile
    var client: PlaybackClient? = null
        private set

    @Volatile
    internal var serviceRunning: Boolean = false

    @Volatile
    internal var serviceListener: (() -> Unit)? = null

    fun register(context: Context, newClient: PlaybackClient) {
        val previous = client
        if (previous != null && previous !== newClient &&
            previous.playbackIsPlaying
        ) {
            // One output at a time: starting music pauses a background
            // video and the other way round.
            runCatching { previous.playbackPause() }
        }
        client = newClient
        if (serviceRunning) {
            serviceListener?.invoke()
        } else {
            // Starting a foreground service is only allowed while the app
            // is in the foreground (or from a few exempt states), which is
            // when playback normally starts. If it is refused, playback
            // still continues in the app, just without the notification.
            runCatching {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, PlaybackService::class.java)
                )
            }
        }
    }

    fun unregister(context: Context, oldClient: PlaybackClient) {
        if (client !== oldClient) return
        client = null
        runCatching {
            context.applicationContext.startService(
                Intent(context.applicationContext, PlaybackService::class.java)
                    .setAction(PlaybackService.ACTION_STOP_SERVICE)
            )
        }
    }

    /** Tell the service the client's state changed (title, playing, position). */
    fun refresh() {
        serviceListener?.invoke()
    }
}

/**
 * Foreground service that keeps background playback alive and shows the
 * media notification with play/pause, next and previous. The platform
 * MediaSession gives the same controls on the lock screen and to
 * headsets and watches. Audio focus is requested here: a permanent loss
 * pauses, a transient loss pauses and resumes, and a duck request lowers
 * the volume until focus returns.
 */
class PlaybackService : Service() {

    private var mediaSession: MediaSession? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false
    private var resumeOnFocusGain = false
    private var ducked = false
    private var lastNotificationKey: String? = null
    private var lastRefreshAtMs = 0L

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        val client = PlaybackHub.client ?: return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                setDucked(false)
                if (client.playbackIsPlaying) client.playbackPause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = client.playbackIsPlaying
                if (client.playbackIsPlaying) client.playbackPause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> setDucked(true)
            AudioManager.AUDIOFOCUS_GAIN -> {
                setDucked(false)
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    client.playbackPlay()
                }
            }
        }
        refresh(force = true)
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Headphones unplugged or Bluetooth disconnected: pause so the
            // sound does not suddenly come out of the speaker.
            val client = PlaybackHub.client ?: return
            if (client.playbackIsPlaying) client.playbackPause()
            refresh(force = true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PlaybackHub.serviceRunning = true
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createChannel()
        mediaSession = MediaSession(this, "TeleCloudPlayback").apply {
            @Suppress("DEPRECATION")
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = dispatch(ACTION_PLAY)
                override fun onPause() = dispatch(ACTION_PAUSE)
                override fun onSkipToNext() = dispatch(ACTION_NEXT)
                override fun onSkipToPrevious() = dispatch(ACTION_PREVIOUS)
                override fun onSeekTo(pos: Long) {
                    PlaybackHub.client?.playbackSeekTo(pos)
                    refresh(force = true)
                }
                override fun onStop() = dispatch(ACTION_STOP)
            })
            isActive = true
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        PlaybackHub.serviceListener = { refresh(force = false) }
        refresh(force = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PLAY, ACTION_PAUSE, ACTION_NEXT, ACTION_PREVIOUS, ACTION_STOP ->
                dispatch(intent.action)
        }
        if (PlaybackHub.client == null) {
            // Started with nothing to play (for example after a restart):
            // still must call startForeground promptly, then stop.
            startForegroundWith(buildNotification(null))
            stopSelf()
            return START_NOT_STICKY
        }
        refresh(force = true)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away stops background playback.
        PlaybackHub.client?.playbackStop()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        PlaybackHub.serviceRunning = false
        if (PlaybackHub.serviceListener != null) PlaybackHub.serviceListener = null
        runCatching { unregisterReceiver(noisyReceiver) }
        abandonFocus()
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun dispatch(action: String?) {
        val client = PlaybackHub.client ?: return
        when (action) {
            ACTION_PLAY -> client.playbackPlay()
            ACTION_PAUSE -> client.playbackPause()
            ACTION_NEXT -> client.playbackNext()
            ACTION_PREVIOUS -> client.playbackPrevious()
            ACTION_STOP -> {
                client.playbackStop()
                // playbackStop unregisters; stop directly as well because
                // a background startService call may be refused.
                if (PlaybackHub.client == null) stopSelf()
                return
            }
        }
        refresh(force = true)
    }

    private fun setDucked(value: Boolean) {
        if (ducked == value) return
        ducked = value
        PlaybackHub.client?.playbackSetDucked(value)
    }

    private fun requestFocus() {
        if (focusHeld) return
        val manager = audioManager ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .setWillPauseWhenDucked(false)
            .build()
        focusRequest = request
        focusHeld = manager.requestAudioFocus(request) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        if (!focusHeld) return
        focusHeld = false
        focusRequest?.let { request ->
            runCatching { audioManager?.abandonAudioFocusRequest(request) }
        }
        focusRequest = null
    }

    private fun refresh(force: Boolean) {
        val client = PlaybackHub.client
        if (client == null) {
            stopSelf()
            return
        }
        if (client.playbackIsPlaying) requestFocus()
        updateSession(client)
        // Players report position a few times a second; rebuilding the
        // notification that often is wasteful, so only rebuild when
        // something visible changed or once a second for the progress.
        val key = listOf(
            client.playbackTitle, client.playbackSubtitle,
            client.playbackIsPlaying, client.playbackDurationMs,
            client.playbackHasNext, client.playbackHasPrevious
        ).joinToString("|")
        val now = System.currentTimeMillis()
        if (!force && key == lastNotificationKey && now - lastRefreshAtMs < 1000L) return
        lastNotificationKey = key
        lastRefreshAtMs = now
        startForegroundWith(buildNotification(client))
    }

    private fun updateSession(client: PlaybackClient) {
        val session = mediaSession ?: return
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, client.playbackTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, client.playbackSubtitle)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, client.playbackDurationMs)
                .build()
        )
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        if (client.playbackHasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (client.playbackHasPrevious) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    if (client.playbackIsPlaying) {
                        PlaybackState.STATE_PLAYING
                    } else {
                        PlaybackState.STATE_PAUSED
                    },
                    client.playbackPositionMs,
                    if (client.playbackIsPlaying) 1f else 0f
                )
                .build()
        )
    }

    private fun startForegroundWith(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Music and video audio playing in the background"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, PlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun buildNotification(client: PlaybackClient?): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val playing = client?.playbackIsPlaying == true
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(client?.playbackTitle ?: "TeleCloud")
            .setContentText(client?.playbackSubtitle ?: "")
            .setContentIntent(openApp)
            .setDeleteIntent(serviceIntent(ACTION_STOP, 4))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                    "Previous", serviceIntent(ACTION_PREVIOUS, 1)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(
                        this,
                        if (playing) {
                            android.R.drawable.ic_media_pause
                        } else {
                            android.R.drawable.ic_media_play
                        }
                    ),
                    if (playing) "Pause" else "Play",
                    serviceIntent(if (playing) ACTION_PAUSE else ACTION_PLAY, 2)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_next),
                    "Next", serviceIntent(ACTION_NEXT, 3)
                ).build()
            )
        val duration = client?.playbackDurationMs ?: 0L
        if (duration > 0L) {
            builder.setProgress(
                duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                (client?.playbackPositionMs ?: 0L)
                    .coerceIn(0L, duration).toInt(),
                false
            )
            builder.setShowWhen(false)
        }
        mediaSession?.let { session ->
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }
        return builder.build()
    }

    companion object {
        const val ACTION_PLAY = "app.telecloud.cloud.playback.PLAY"
        const val ACTION_PAUSE = "app.telecloud.cloud.playback.PAUSE"
        const val ACTION_NEXT = "app.telecloud.cloud.playback.NEXT"
        const val ACTION_PREVIOUS = "app.telecloud.cloud.playback.PREVIOUS"
        const val ACTION_STOP = "app.telecloud.cloud.playback.STOP"
        const val ACTION_STOP_SERVICE = "app.telecloud.cloud.playback.STOP_SERVICE"
        private const val CHANNEL_ID = "telecloud_playback"
        private const val NOTIFICATION_ID = 4101
    }
}

/**
 * Picture-in-picture state for the video player. The video screen fills
 * this in while it is open; MainActivity reads it on Home press
 * (onUserLeaveHint) and for the PiP window's play/pause button.
 */
object PipController {
    const val ACTION_TOGGLE = "app.telecloud.cloud.pip.TOGGLE"

    /** True while a video player screen is open. */
    @Volatile
    var videoOpen: Boolean = false

    /** The "Picture-in-picture on Home" player setting. */
    @Volatile
    var enabledOnHome: Boolean = true

    @Volatile
    var isPlaying: Boolean = false

    @Volatile
    var videoWidth: Int = 16

    @Volatile
    var videoHeight: Int = 9

    @Volatile
    var onTogglePlay: (() -> Unit)? = null

    @Volatile
    var onModeChanged: ((Boolean) -> Unit)? = null

    /**
     * Set while an external screen the user asked for (subtitle file
     * picker, share sheet) is opening, so leaving for that screen does
     * not shrink the video into PiP.
     */
    @Volatile
    var suppressAutoPip: Boolean = false

    fun clear() {
        videoOpen = false
        isPlaying = false
        suppressAutoPip = false
        onTogglePlay = null
        onModeChanged = null
    }

    fun params(context: Context): PictureInPictureParams {
        val width = videoWidth.coerceAtLeast(1)
        val height = videoHeight.coerceAtLeast(1)
        // PiP aspect ratios must stay between about 0.42 and 2.39.
        val ratio = (width.toFloat() / height.toFloat()).coerceIn(0.42f, 2.39f)
        val aspect = Rational((ratio * 1000).toInt().coerceAtLeast(1), 1000)
        val toggleIntent = PendingIntent.getBroadcast(
            context, 7,
            Intent(ACTION_TOGGLE).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleAction = RemoteAction(
            Icon.createWithResource(
                context,
                if (isPlaying) {
                    android.R.drawable.ic_media_pause
                } else {
                    android.R.drawable.ic_media_play
                }
            ),
            if (isPlaying) "Pause" else "Play",
            if (isPlaying) "Pause video" else "Play video",
            toggleIntent
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(listOf(toggleAction))
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(
                videoOpen && enabledOnHome && isPlaying && !suppressAutoPip
            )
        }
        return builder.build()
    }

    /** Enter PiP now. Returns false when the device or state does not allow it. */
    fun enter(activity: Activity): Boolean {
        if (!videoOpen || activity.isInPictureInPictureMode) return false
        if (!activity.packageManager.hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE
            )
        ) {
            return false
        }
        return runCatching {
            activity.enterPictureInPictureMode(params(activity))
        }.getOrDefault(false)
    }

    /** Home was pressed: enter PiP when the setting is on and video is playing. */
    fun onUserLeaveHint(activity: Activity) {
        if (suppressAutoPip) return
        if (videoOpen && enabledOnHome && isPlaying) enter(activity)
    }
}
