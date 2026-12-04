package com.fayyeon.livenotif

import android.app.Notification
import android.app.PendingIntent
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
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

internal enum class OutputDeviceType {
    PHONE,
    HEADPHONES,
    EARBUDS,
    LAPTOP,
    TV,
}

internal data class LiveTimerState(
    val key: String,
    val packageName: String,
    val title: String,
    val subtitle: String,
    val baseTimeMs: Long,
    val isCountDown: Boolean,
    val isPaused: Boolean,
    val pauseResumeIntent: PendingIntent?,
    val stopResetIntent: PendingIntent?,
    val contentIntent: PendingIntent?,
)

class LiveMediaNotificationListener : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var activeTimer: LiveTimerState? = null
    private var overlay: LiveOverlayController? = null

    private val positionTicker = object : Runnable {
        override fun run() {
            val ctrl = activeController
            if (ctrl != null) {
                val pb = ctrl.playbackState
                if (pb != null) {
                    val meta = ctrl.metadata
                    val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
                    val isPlaying = pb.state == PlaybackState.STATE_PLAYING
                    val pos = computePosition(pb, duration)
                    overlay?.updatePositionOnly(pos, duration, isPlaying)
                    if (isPlaying) {
                        handler.postDelayed(this, 500L)
                    }
                    return
                }
            }
            val timer = activeTimer
            if (timer != null && !timer.isPaused) {
                overlay?.updateTimerTick(timer)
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
            onOpenApp = { openActiveMediaApp() },
            onOpenOutputSwitcher = { openNativeMediaOutputSwitcher() },
            onTimerPauseResume = {
                val timer = activeTimer ?: return@LiveOverlayController
                val sent = runCatching { timer.pauseResumeIntent?.send(); timer.pauseResumeIntent != null }.getOrDefault(false)
                if (!sent) launchPackage(timer.packageName)
                handler.postDelayed({ refreshTimers() }, 350L)
            },
            onTimerStopReset = {
                val timer = activeTimer ?: return@LiveOverlayController
                val sent = runCatching { timer.stopResetIntent?.send(); timer.stopResetIntent != null }.getOrDefault(false)
                if (!sent) launchPackage(timer.packageName)
                handler.postDelayed({ refreshTimers() }, 500L)
            },
            onTimerOpenApp = {
                val timer = activeTimer ?: return@LiveOverlayController
                val sent = runCatching { timer.contentIntent?.send(); true }.getOrDefault(false)
                if (!sent) launchPackage(timer.packageName)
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
        refreshTimers()
        refreshSessions()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null && isTimerNotification(sbn)) {
            refreshTimers()
        }
        if (activeController == null) {
            refreshSessions()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && activeTimer?.key == sbn.key) {
            refreshTimers()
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
        activeTimer = null
        overlay?.hideAll()
        overlay = null
    }

    private fun openActiveMediaApp() {
        val ctrl = activeController ?: return
        val sessionActivity = ctrl.sessionActivity
        if (sessionActivity != null) {
            val sent = runCatching { sessionActivity.send(); true }.getOrDefault(false)
            if (sent) return
        }
        launchPackage(ctrl.packageName)
    }

    private fun launchPackage(pkg: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { startActivity(launch) }
    }

    private fun openNativeMediaOutputSwitcher() {
        val pkg = activeController?.packageName
        val panelIntent = Intent("com.android.settings.panel.action.MEDIA_OUTPUT").apply {
            if (!pkg.isNullOrBlank()) {
                putExtra("com.android.settings.panel.extra.PACKAGE_NAME", pkg)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { startActivity(panelIntent); true }.getOrDefault(false)) return

        val sysUiIntent = Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG").apply {
            if (!pkg.isNullOrBlank()) {
                putExtra("package_name", pkg)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { startActivity(sysUiIntent); true }.getOrDefault(false)) return

        val btIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(btIntent) }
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

    private fun refreshTimers() {
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val timerSbn = active.firstOrNull { isTimerNotification(it) }
        activeTimer = timerSbn?.let { parseTimerNotification(it) }
        pushState()
    }

    private fun isTimerNotification(sbn: StatusBarNotification): Boolean {
        val notif = sbn.notification ?: return false
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) == 0) return false
        val extras = notif.extras ?: return false
        val pkg = sbn.packageName.lowercase()
        val showsChrono = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val isClockPkg = pkg.contains("clock") || pkg.contains("deskclock") || pkg.contains("timer") || pkg.contains("stopwatch")
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.lowercase().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.lowercase().orEmpty()
        val timerWords = listOf("timer", "stopwatch", "countdown", "count down")
        val timerLabel = (timerWords.any(title::contains) || timerWords.any(text::contains))
        val hasTimerActions = notif.actions.orEmpty().any { action ->
            val label = action.title?.toString()?.lowercase().orEmpty()
            listOf("pause", "resume", "stop", "reset", "cancel", "lap").any(label::contains)
        }
        return showsChrono || ((isClockPkg || timerLabel) && (timerLabel || hasTimerActions))
    }

    private fun parseTimerNotification(sbn: StatusBarNotification): LiveTimerState {
        val notif = sbn.notification
        val extras = notif.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() } ?: "Timer"
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val isCountDown = extras.getBoolean("android.chronometerCountDown", false)
        val actions = notif.actions.orEmpty()
        val pauseResume = actions.firstOrNull {
            val t = it.title?.toString()?.lowercase() ?: ""
            t.contains("pause") || t.contains("resume") || t.contains("start") || t.contains("continue")
        }?.actionIntent
        val stopReset = actions.firstOrNull {
            val t = it.title?.toString()?.lowercase() ?: ""
            t.contains("stop") || t.contains("reset") || t.contains("cancel") || t.contains("delete") || t.contains("lap")
        }?.actionIntent
        val isPaused = actions.any {
            val t = it.title?.toString()?.lowercase() ?: ""
            t.contains("resume") || t.contains("start")
        } && !actions.any {
            val t = it.title?.toString()?.lowercase() ?: ""
            t.contains("pause")
        }
        return LiveTimerState(
            key = sbn.key,
            packageName = sbn.packageName,
            title = title,
            subtitle = text,
            baseTimeMs = notif.`when`,
            isCountDown = isCountDown,
            isPaused = isPaused,
            pauseResumeIntent = pauseResume,
            stopResetIntent = stopReset,
            contentIntent = notif.contentIntent,
        )
    }

    private fun pushState() {
        handler.removeCallbacks(positionTicker)
        val ctrl = activeController
        val pb = ctrl?.playbackState
        val meta = ctrl?.metadata
        if (ctrl != null && pb != null &&
            pb.state != PlaybackState.STATE_NONE &&
            pb.state != PlaybackState.STATE_STOPPED
        ) {
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: ""
            val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: ""
            if (title.isNotBlank() || artist.isNotBlank()) {
                val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
                val position = computePosition(pb, duration)
                val isPlaying = pb.state == PlaybackState.STATE_PLAYING
                val art = extractBitmap(meta)
                val appIcon = runCatching { packageManager.getApplicationIcon(ctrl.packageName) }.getOrNull()
                val rating = meta?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
                    ?: meta?.getRating(MediaMetadata.METADATA_KEY_RATING)
                val isLiked = rating?.let { it.isThumbUp || it.hasHeart() } ?: false
                val shuffleAction = findCustomAction(pb, "shuffle")
                val (devName, devType) = resolveOutputDevice()
                val state = LiveMediaState(
                    packageName = ctrl.packageName,
                    title = title,
                    artist = artist,
                    outputDevice = devName,
                    outputDeviceType = devType,
                    isPlaying = isPlaying,
                    positionMs = position,
                    durationMs = duration,
                    albumArt = art,
                    appIcon = appIcon,
                    isLiked = isLiked,
                    hasShuffle = shuffleAction != null,
                    isShuffled = false,
                )
                overlay?.update(state, activeTimer)
                if (isPlaying) {
                    handler.postDelayed(positionTicker, 500L)
                }
                return
            }
        }

        val timer = activeTimer
        overlay?.update(null, timer)
        if (timer != null && !timer.isPaused) {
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

    private fun resolveOutputDevice(): Pair<String, OutputDeviceType> {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val bt = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }
        if (bt != null) {
            val name = bt.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
            val lower = name.lowercase()
            val type = when {
                lower.contains("buds") || lower.contains("pod") || lower.contains("tws") || lower.contains("ear") ->
                    OutputDeviceType.EARBUDS
                lower.contains("pc") || lower.contains("laptop") || lower.contains("mac") || lower.contains("windows") ->
                    OutputDeviceType.LAPTOP
                else -> OutputDeviceType.HEADPHONES
            }
            return name to type
        }
        val wired = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (wired != null) return getString(R.string.output_wired) to OutputDeviceType.HEADPHONES
        val tv = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_HDMI || it.type == AudioDeviceInfo.TYPE_HDMI_ARC
        }
        if (tv != null) return (tv.productName?.toString()?.takeIf { it.isNotBlank() } ?: "TV") to OutputDeviceType.TV
        return getString(R.string.output_phone_speaker) to OutputDeviceType.PHONE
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
