package app.aerimusic.aeri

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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import java.io.File

class MediaPlaybackService : Service() {
    private lateinit var session: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var focusRequest: AudioFocusRequest
    private var noisyRegistered = false
    private var hasAudioFocus = false
    private var pausedByTransientFocus = false
    private var isForeground = false
    private var dismissedByUser = false

    private var currentTitle = ""
    private var currentArtist = ""
    private var currentAlbum = ""
    private var currentDurationMs = 0L
    private var currentCoverPath = ""
    private var currentCover: Bitmap? = null
    private var lastStateCode = 0
    private var lastPosMs = 0L
    private var lastSpeed = 0f
    private var lastShuffle = false
    private var lastRepeatCode = 0
    private var lastLiked = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (shuttingDown) return
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                NativeBridge.nativeOnMediaAction(ACTION_PAUSE, 0L)
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (shuttingDown) return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                NativeBridge.nativeOnMediaAction(ACTION_DUCK, 1L)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                NativeBridge.nativeOnMediaAction(ACTION_DUCK, 0L)
                if (lastStateCode == 2) {
                    pausedByTransientFocus = true
                    NativeBridge.nativeOnMediaAction(ACTION_PAUSE, 0L)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                pausedByTransientFocus = false
                NativeBridge.nativeOnMediaAction(ACTION_DUCK, 0L)
                NativeBridge.nativeOnMediaAction(ACTION_PAUSE, 0L)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                NativeBridge.nativeOnMediaAction(ACTION_DUCK, 0L)
                if (pausedByTransientFocus) {
                    pausedByTransientFocus = false
                    NativeBridge.nativeOnMediaAction(ACTION_PLAY, 0L)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        AeriLog.i("Service", "onCreate")
        ensureChannels(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener)
            .build()

        val extras = Bundle().apply {
            putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS", true)
            putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT", true)
        }
        session = MediaSessionCompat(this, "AeriMediaSession").apply {
            setExtras(extras)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_PLAY, 0L)
                }
                override fun onPause() {
                    if (shuttingDown) return
                    pausedByTransientFocus = false
                    NativeBridge.nativeOnMediaAction(ACTION_PAUSE, 0L)
                }
                override fun onSkipToNext() {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_NEXT, 0L)
                }
                override fun onSkipToPrevious() {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_PREV, 0L)
                }
                override fun onStop() {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_STOP, 0L)
                }
                override fun onSeekTo(pos: Long) {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_SEEK_TO, pos)
                }
                override fun onFastForward() {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_FF, 0L)
                }
                override fun onRewind() {
                    if (!shuttingDown) NativeBridge.nativeOnMediaAction(ACTION_RW, 0L)
                }
                override fun onSetShuffleMode(shuffleMode: Int) {
                    if (shuttingDown) return
                    val on = shuffleMode != PlaybackStateCompat.SHUFFLE_MODE_NONE
                    NativeBridge.nativeOnMediaAction(ACTION_SET_SHUFFLE, if (on) 1L else 0L)
                }
                override fun onSetRepeatMode(repeatMode: Int) {
                    if (shuttingDown) return
                    val mode = when (repeatMode) {
                        PlaybackStateCompat.REPEAT_MODE_ONE -> 1L
                        PlaybackStateCompat.REPEAT_MODE_ALL -> 2L
                        else -> 0L
                    }
                    NativeBridge.nativeOnMediaAction(ACTION_SET_REPEAT, mode)
                }
                override fun onCustomAction(action: String?, extras: Bundle?) {
                    if (shuttingDown) return
                    when (action) {
                        CUSTOM_ACTION_LIKE -> NativeBridge.nativeOnMediaAction(ACTION_TOGGLE_LIKE, 0L)
                        CUSTOM_ACTION_SHUFFLE -> NativeBridge.nativeOnMediaAction(ACTION_TOGGLE_SHUFFLE, 0L)
                    }
                }
            })
            isActive = true
        }

        // Hydrate any metadata/playback pushed before the service instance finished creating.
        pendingMeta?.let { applyMetadata(it.title, it.artist, it.album, it.durationMs, it.coverPath) }
        pendingPlayback?.let {
            lastPosMs = it.posMs
            lastSpeed = it.speed
            lastShuffle = it.shuffle
            lastRepeatCode = it.repeatCode
            lastLiked = it.liked
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (shuttingDown) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent != null) {
            MediaButtonReceiver.handleIntent(session, intent)
            when (intent.action) {
                CMD_METADATA -> {
                    val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                    val artist = intent.getStringExtra(EXTRA_ARTIST).orEmpty()
                    val album = intent.getStringExtra(EXTRA_ALBUM).orEmpty()
                    val durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
                    val coverPath = intent.getStringExtra(EXTRA_COVER_PATH).orEmpty()
                    applyMetadata(title, artist, album, durationMs, coverPath)
                }
                CMD_PLAYBACK -> {
                    val stateCode = intent.getIntExtra(EXTRA_STATE, 0)
                    val posMs = intent.getLongExtra(EXTRA_POSITION_MS, 0L)
                    val speed = intent.getFloatExtra(EXTRA_SPEED, 0f)
                    val shuffle = intent.getBooleanExtra(EXTRA_SHUFFLE, false)
                    val repeatCode = intent.getIntExtra(EXTRA_REPEAT, 0)
                    val liked = intent.getBooleanExtra(EXTRA_LIKED, false)
                    handlePlayback(stateCode, posMs, speed, shuffle, repeatCode, liked)
                }
                CMD_ACTION -> {
                    val actionCode = intent.getIntExtra(EXTRA_ACTION_CODE, 0)
                    if (actionCode == ACTION_PAUSE || actionCode == ACTION_TOGGLE) {
                        pausedByTransientFocus = false
                    }
                    NativeBridge.nativeOnMediaAction(actionCode, 0L)
                }
                CMD_DISMISSED -> {
                    dismissedByUser = true
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun applyMetadata(title: String, artist: String, album: String, durationMs: Long, coverPath: String) {
        if (shuttingDown) return
        currentTitle = title
        currentArtist = artist
        currentAlbum = album
        currentDurationMs = durationMs
        if (coverPath != currentCoverPath || (coverPath.isNotEmpty() && currentCover == null)) {
            currentCoverPath = coverPath
            currentCover = loadBitmap(coverPath)
        } else if (coverPath.isEmpty()) {
            currentCover = null
        }
        updateMetadata()
        if (lastStateCode == 2) {
            showForeground(true)
        } else if (lastStateCode == 1 && !dismissedByUser) {
            postNotification(false)
        }
    }

    private fun handlePlayback(
        stateCode: Int,
        posMs: Long,
        speed: Float,
        shuffle: Boolean,
        repeatCode: Int,
        liked: Boolean,
    ) {
        if (shuttingDown) return
        val prevShuffle = lastShuffle
        val prevLiked = lastLiked
        val prevState = lastStateCode
        lastStateCode = stateCode
        lastPosMs = posMs
        lastSpeed = speed
        lastShuffle = shuffle
        lastRepeatCode = repeatCode
        lastLiked = liked

        val playbackState = when (stateCode) {
            2 -> PlaybackStateCompat.STATE_PLAYING
            1 -> PlaybackStateCompat.STATE_PAUSED
            else -> PlaybackStateCompat.STATE_STOPPED
        }
        val actions = (if (stateCode == 2) PlaybackStateCompat.ACTION_PAUSE else PlaybackStateCompat.ACTION_PLAY) or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_REWIND or
            PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE or
            PlaybackStateCompat.ACTION_SET_REPEAT_MODE

        val shuffleIcon = if (shuffle) R.drawable.ic_media_shuffle_on else R.drawable.ic_media_shuffle_off
        val likeIcon = if (liked) R.drawable.ic_media_heart_filled else R.drawable.ic_media_heart_outline

        val stateBuilder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(playbackState, posMs, speed, SystemClock.elapsedRealtime())
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(CUSTOM_ACTION_SHUFFLE, "Shuffle", shuffleIcon).build(),
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(CUSTOM_ACTION_LIKE, "Like", likeIcon).build(),
            )
        session.setPlaybackState(stateBuilder.build())
        session.setShuffleMode(
            if (shuffle) PlaybackStateCompat.SHUFFLE_MODE_ALL else PlaybackStateCompat.SHUFFLE_MODE_NONE,
        )
        session.setRepeatMode(
            when (repeatCode) {
                1 -> PlaybackStateCompat.REPEAT_MODE_ONE
                2 -> PlaybackStateCompat.REPEAT_MODE_ALL
                else -> PlaybackStateCompat.REPEAT_MODE_NONE
            },
        )

        val needNotifRefresh = prevState != stateCode || prevShuffle != shuffle || prevLiked != liked
        if (stateCode == 2) {
            dismissedByUser = false
            pausedByTransientFocus = false
            if (!hasAudioFocus) {
                val res = audioManager.requestAudioFocus(focusRequest)
                hasAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            registerNoisy()
            if (!isForeground || needNotifRefresh) {
                showForeground(true)
            }
        } else if (stateCode == 1) {
            unregisterNoisy()
            if (isForeground) {
                stopForeground(STOP_FOREGROUND_DETACH)
                isForeground = false
            }
            if (!dismissedByUser && needNotifRefresh) {
                postNotification(false)
            }
        } else {
            unregisterNoisy()
            releaseFocus()
            pausedByTransientFocus = false
            isForeground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            runCatching { notificationManager.cancel(NOTIF_ID) }
            stopSelf()
        }
    }

    private fun updateMetadata() {
        val dur = if (currentDurationMs > 0L) currentDurationMs else -1L
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, currentAlbum)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, currentArtist)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur)
        val cover = currentCover
        if (cover != null) {
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, cover)
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, cover)
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, cover)
        }
        session.setMetadata(builder.build())
    }

    private fun showForeground(playing: Boolean) {
        val notification = buildNotification(playing)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
        }.isSuccess
        if (started) {
            isForeground = true
        } else {
            isForeground = false
            runCatching { notificationManager.notify(NOTIF_ID, notification) }
        }
    }

    private fun postNotification(playing: Boolean) {
        val notification = buildNotification(playing)
        runCatching { notificationManager.notify(NOTIF_ID, notification) }
    }

    private fun buildNotification(playing: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING, true)
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = Intent(this, MediaPlaybackService::class.java).apply {
            action = CMD_DISMISSED
        }
        val dismissPending = PendingIntent.getService(
            this,
            99,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val actionIntent = { code: Int, req: Int ->
            val i = Intent(this, MediaPlaybackService::class.java).apply {
                action = CMD_ACTION
                putExtra(EXTRA_ACTION_CODE, code)
            }
            PendingIntent.getService(
                this,
                req,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val shuffleIcon = if (lastShuffle) R.drawable.ic_media_shuffle_on else R.drawable.ic_media_shuffle_off
        val playPauseIcon = if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play
        val playPauseLabel = if (playing) "Pause" else "Play"
        val likeIcon = if (lastLiked) R.drawable.ic_media_heart_filled else R.drawable.ic_media_heart_outline

        return NotificationCompat.Builder(this, PLAYBACK_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_aeri)
            .setContentTitle(currentTitle.ifEmpty { getString(R.string.app_name) })
            .setContentText(currentArtist)
            .setSubText(currentAlbum.ifEmpty { null })
            .setLargeIcon(currentCover)
            .setColorized(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPending)
            .setDeleteIntent(dismissPending)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .setSilent(true)
            .addAction(shuffleIcon, "Shuffle", actionIntent(ACTION_TOGGLE_SHUFFLE, 4))
            .addAction(R.drawable.ic_media_prev, "Previous", actionIntent(ACTION_PREV, 1))
            .addAction(playPauseIcon, playPauseLabel, actionIntent(if (playing) ACTION_PAUSE else ACTION_PLAY, if (playing) 2 else 6))
            .addAction(R.drawable.ic_media_next, "Next", actionIntent(ACTION_NEXT, 3))
            .addAction(likeIcon, "Like", actionIntent(ACTION_TOGGLE_LIKE, 5))
            .setStyle(
                MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(1, 2, 3),
            )
            .build()
    }

    private fun registerNoisy() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyRegistered = true
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        runCatching { unregisterReceiver(noisyReceiver) }
        noisyRegistered = false
    }

    private fun releaseFocus() {
        if (hasAudioFocus) {
            audioManager.abandonAudioFocusRequest(focusRequest)
            hasAudioFocus = false
        }
    }

    private fun teardownForShutdown() {
        shuttingDown = true
        if (activeInstance === this) {
            activeInstance = null
        }
        pendingMeta = null
        pendingPlayback = null
        mainHandler.removeCallbacksAndMessages(null)
        unregisterNoisy()
        releaseFocus()
        pausedByTransientFocus = false
        isForeground = false
        runCatching { UsbDacManager.clearPreferred(this) }
        runCatching { session.isActive = false }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { notificationManager.cancel(NOTIF_ID) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AeriLog.i("Service", "onTaskRemoved")
        teardownForShutdown()
        runCatching { NativeBridge.nativeShutdown() }
        MainActivity.finishForShutdown()
        stopSelf()
        super.onTaskRemoved(rootIntent)
        scheduleCleanExit(300L)
    }

    override fun onDestroy() {
        AeriLog.i("Service", "onDestroy shuttingDown=$shuttingDown")
        if (activeInstance === this) {
            activeInstance = null
        }
        unregisterNoisy()
        releaseFocus()
        runCatching { session.isActive = false }
        runCatching { session.release() }
        super.onDestroy()
        if (shuttingDown) {
            scheduleCleanExit(150L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    data class PendingMeta(
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val coverPath: String,
    )

    data class PendingPlayback(
        val stateCode: Int,
        val posMs: Long,
        val speed: Float,
        val shuffle: Boolean,
        val repeatCode: Int,
        val liked: Boolean,
    )

    companion object {
        const val PLAYBACK_CHANNEL_ID = "aeri_playback"
        const val NOTIF_ID = 1001

        const val CMD_METADATA = "app.aerimusic.aeri.CMD_METADATA"
        const val CMD_PLAYBACK = "app.aerimusic.aeri.CMD_PLAYBACK"
        const val CMD_ACTION = "app.aerimusic.aeri.CMD_ACTION"
        const val CMD_DISMISSED = "app.aerimusic.aeri.CMD_DISMISSED"

        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_ALBUM = "album"
        const val EXTRA_DURATION_MS = "duration_ms"
        const val EXTRA_COVER_PATH = "cover_path"
        const val EXTRA_STATE = "state"
        const val EXTRA_POSITION_MS = "position_ms"
        const val EXTRA_SPEED = "speed"
        const val EXTRA_SHUFFLE = "shuffle"
        const val EXTRA_REPEAT = "repeat"
        const val EXTRA_LIKED = "liked"
        const val EXTRA_ACTION_CODE = "action_code"

        private const val CUSTOM_ACTION_LIKE = "app.aerimusic.aeri.ACTION_LIKE"
        private const val CUSTOM_ACTION_SHUFFLE = "app.aerimusic.aeri.ACTION_SHUFFLE"

        private const val ACTION_PLAY = 1
        private const val ACTION_PAUSE = 2
        private const val ACTION_TOGGLE = 3
        private const val ACTION_NEXT = 4
        private const val ACTION_PREV = 5
        private const val ACTION_STOP = 6
        private const val ACTION_SEEK_TO = 7
        private const val ACTION_FF = 8
        private const val ACTION_RW = 9
        private const val ACTION_SET_SHUFFLE = 10
        private const val ACTION_SET_REPEAT = 11
        private const val ACTION_TOGGLE_LIKE = 12
        private const val ACTION_TOGGLE_SHUFFLE = 13
        private const val ACTION_DUCK = 14

        private val mainHandler = Handler(Looper.getMainLooper())
        private val exitRunnable = Runnable { kotlin.system.exitProcess(0) }

        @Volatile var shuttingDown = false
        @Volatile var activeInstance: MediaPlaybackService? = null
        @Volatile var pendingMeta: PendingMeta? = null
        @Volatile var pendingPlayback: PendingPlayback? = null

        fun scheduleCleanExit(delayMs: Long) {
            mainHandler.removeCallbacks(exitRunnable)
            mainHandler.postDelayed(exitRunnable, delayMs)
        }

        fun stopForShutdown(context: Context) {
            AeriLog.i("Service", "stopForShutdown active=${activeInstance != null}")
            shuttingDown = true
            pendingMeta = null
            pendingPlayback = null
            mainHandler.removeCallbacksAndMessages(null)
            val inst = activeInstance
            if (inst != null) {
                inst.teardownForShutdown()
                inst.stopSelf()
            } else {
                runCatching {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(NOTIF_ID)
                }
                runCatching { context.stopService(Intent(context, MediaPlaybackService::class.java)) }
            }
        }

        fun updatePendingMetadata(title: String, artist: String, album: String, durationMs: Long, coverPath: String) {
            if (shuttingDown) return
            pendingMeta = PendingMeta(title, artist, album, durationMs, coverPath)
        }

        fun updatePendingPlayback(
            stateCode: Int,
            posMs: Long,
            speed: Float,
            shuffle: Boolean,
            repeatCode: Int,
            liked: Boolean,
        ) {
            if (shuttingDown) return
            pendingPlayback = PendingPlayback(stateCode, posMs, speed, shuffle, repeatCode, liked)
        }

        fun dispatchMetadata(title: String, artist: String, album: String, durationMs: Long, coverPath: String) {
            if (shuttingDown) return
            updatePendingMetadata(title, artist, album, durationMs, coverPath)
            mainHandler.post {
                if (!shuttingDown) {
                    activeInstance?.applyMetadata(title, artist, album, durationMs, coverPath)
                }
            }
        }

        fun dispatchPlayback(
            stateCode: Int,
            posMs: Long,
            speed: Float,
            shuffle: Boolean,
            repeatCode: Int,
            liked: Boolean,
        ) {
            if (shuttingDown) return
            updatePendingPlayback(stateCode, posMs, speed, shuffle, repeatCode, liked)
            mainHandler.post {
                if (!shuttingDown) {
                    activeInstance?.handlePlayback(stateCode, posMs, speed, shuffle, repeatCode, liked)
                }
            }
        }

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val playback = NotificationChannel(
                PLAYBACK_CHANNEL_ID,
                "Playback",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(playback)
        }

        fun loadBitmap(path: String): Bitmap? {
            if (path.isEmpty()) return null
            val clean = path.removePrefix("file://")
            val f = File(clean)
            if (!f.exists() || f.length() == 0L) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, bounds)
                val maxSrc = maxOf(bounds.outWidth, bounds.outHeight)
                if (maxSrc <= 0) return null
                var sample = 1
                while (maxSrc / (sample * 2) >= 512) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return null
                val sq = if (decoded.width != decoded.height) {
                    val side = minOf(decoded.width, decoded.height)
                    val x = (decoded.width - side) / 2
                    val y = (decoded.height - side) / 2
                    Bitmap.createBitmap(decoded, x, y, side, side).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
                if (sq.width > 512 || sq.height > 512) {
                    Bitmap.createScaledBitmap(sq, 512, 512, true).also {
                        if (it !== sq) sq.recycle()
                    }
                } else {
                    sq
                }
            }.getOrNull()
        }
    }
}
