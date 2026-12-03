package com.fayyeon.livenotif

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class LiveMediaNotificationListener : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var overlay: LiveOverlayController? = null

    private val positionTicker = object : Runnable {
        override fun run() {
            val ctrl = activeController ?: return
            val pb = ctrl.playbackState ?: return
            val meta = ctrl.metadata
            val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
            val isPlaying = pb.state == PlaybackState.STATE_PLAYING
            val pos = computePosition(pb, duration)
            overlay?.updatePositionOnly(pos, duration, isPlaying)
            if (isPlaying) {
                handler.postDelayed(this, 500L)
            }
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        pickController(controllers.orEmpty())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            pushState()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            pushState()
        }

        override fun onSessionDestroyed() {
            refreshSessions()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        overlay = LiveOverlayController(
            context = this,
            onPlayPause = {
                val ctrl = activeController ?: return@LiveOverlayController
                val playing = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) ctrl.transportControls.pause() else ctrl.transportControls.play()
            },
            onNext = { activeController?.transportControls?.skipToNext() },
            onPrevious = { activeController?.transportControls?.skipToPrevious() },
            onSeekTo = { pos -> activeController?.transportControls?.seekTo(pos) },
            onLike = { triggerLike() },
            onShuffle = { triggerShuffle() },
            onOpenApp = {
                val pkg = activeController?.packageName ?: return@LiveOverlayController
                packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { startActivity(this) }
                }
            },
        )
        mediaSessionManager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val component = ComponentName(this, LiveMediaNotificationListener::class.java)
        runCatching {
            mediaSessionManager?.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
        }
        LiveAccessibilityService.onConnectedCallback = {
            handler.post {
                overlay?.hideAll()
                pushState()
            }
        }
        LiveAccessibilityService.onSystemUiChangedCallback = { blocked ->
            handler.post {
                overlay?.setBlockedBySystemUi(blocked)
            }
        }
        overlay?.setBlockedBySystemUi(LiveAccessibilityService.isBlockedBySystemUi)
        refreshSessions()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Re-check overlay permission / active sessions if overlay isn't shown yet
        if (activeController == null) {
            refreshSessions()
        }
    }

    override fun onListenerDisconnected() {
        cleanup()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        handler.removeCallbacks(positionTicker)
        runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        runCatching { activeController?.unregisterCallback(controllerCallback) }
        activeController = null
        overlay?.hideAll()
        overlay = null
    }

    private fun refreshSessions() {
        val component = ComponentName(this, LiveMediaNotificationListener::class.java)
        val controllers = runCatching { mediaSessionManager?.getActiveSessions(component) }.getOrNull().orEmpty()
        pickController(controllers)
    }

    private fun pickController(controllers: List<MediaController>) {
        val chosen =
            controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: controllers.firstOrNull {
                    val s = it.playbackState?.state
                    s == PlaybackState.STATE_PAUSED || s == PlaybackState.STATE_BUFFERING
                }

        if (chosen?.sessionToken != activeController?.sessionToken) {
            runCatching { activeController?.unregisterCallback(controllerCallback) }
            activeController = chosen
            chosen?.registerCallback(controllerCallback, handler)
        }
        pushState()
    }

    private fun pushState() {
        handler.removeCallbacks(positionTicker)
        val ctrl = activeController
        val pb = ctrl?.playbackState
        val meta = ctrl?.metadata
        if (ctrl == null || pb == null ||
            pb.state == PlaybackState.STATE_NONE ||
            pb.state == PlaybackState.STATE_STOPPED
        ) {
            overlay?.update(null)
            return
        }

        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        if (title.isBlank() && artist.isBlank()) {
            overlay?.update(null)
            return
        }

        val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val position = computePosition(pb, duration)
        val isPlaying = pb.state == PlaybackState.STATE_PLAYING
        val art = extractBitmap(meta)
        val appIcon = runCatching { packageManager.getApplicationIcon(ctrl.packageName) }.getOrNull()

        val rating = meta?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            ?: meta?.getRating(MediaMetadata.METADATA_KEY_RATING)
        val isLiked = rating?.let { it.isThumbUp || it.hasHeart() } ?: false

        val shuffleAction = findCustomAction(pb, "shuffle")
        val state = LiveMediaState(
            packageName = ctrl.packageName,
            title = title,
            artist = artist,
            outputDevice = resolveOutputDeviceName(),
            isPlaying = isPlaying,
            positionMs = position,
            durationMs = duration,
            albumArt = art,
            appIcon = appIcon,
            isLiked = isLiked,
            hasShuffle = shuffleAction != null,
            isShuffled = false,
        )
        overlay?.update(state)
        if (isPlaying) {
            handler.postDelayed(positionTicker, 500L)
        }
    }

    private fun computePosition(pb: PlaybackState, duration: Long): Long {
        val base = pb.position.coerceAtLeast(0L)
        if (pb.state != PlaybackState.STATE_PLAYING) return base
        val elapsed = (SystemClock.elapsedRealtime() - pb.lastPositionUpdateTime).coerceAtLeast(0L)
        val current = base + (elapsed * pb.playbackSpeed).toLong()
        return if (duration > 0L) current.coerceIn(0L, duration) else current
    }

    private fun extractBitmap(meta: MediaMetadata?): Bitmap? {
        if (meta == null) return null
        val direct =
            meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (direct != null) return direct

        val uriStr =
            meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
                ?: return null
        return runCatching {
            contentResolver.openInputStream(Uri.parse(uriStr))?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    private fun resolveOutputDeviceName(): String {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val bt = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }
        if (bt != null) return bt.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
        val wired = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (wired != null) return getString(R.string.output_wired)
        return getString(R.string.output_phone_speaker)
    }

    private fun findCustomAction(pb: PlaybackState, keyword: String): PlaybackState.CustomAction? =
        pb.customActions.firstOrNull {
            it.action.contains(keyword, ignoreCase = true) ||
                it.name.toString().contains(keyword, ignoreCase = true)
        }

    private fun triggerLike() {
        val ctrl = activeController ?: return
        val pb = ctrl.playbackState
        val customLike = pb?.let {
            findCustomAction(it, "like")
                ?: findCustomAction(it, "fav")
                ?: findCustomAction(it, "heart")
        }
        if (customLike != null) {
            ctrl.transportControls.sendCustomAction(customLike, null)
            return
        }
        val meta = ctrl.metadata
        val rating = meta?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            ?: meta?.getRating(MediaMetadata.METADATA_KEY_RATING)
        val currentlyLiked = rating?.let { it.isThumbUp || it.hasHeart() } ?: false
        ctrl.transportControls.setRating(Rating.newHeartRating(!currentlyLiked))
    }

    private fun triggerShuffle() {
        val ctrl = activeController ?: return
        val pb = ctrl.playbackState ?: return
        findCustomAction(pb, "shuffle")?.let {
            ctrl.transportControls.sendCustomAction(it, null)
        }
    }
}
