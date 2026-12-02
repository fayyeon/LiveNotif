package com.oneui.livenotif

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

class LiveAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        onConnectedCallback?.invoke()
        checkSystemUiState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            checkSystemUiState()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun checkSystemUiState() {
        val blocked = computeIsBlockedBySystemUi()
        if (blocked != isBlockedBySystemUi) {
            isBlockedBySystemUi = blocked
            onSystemUiChangedCallback?.invoke(blocked)
        }
    }

    private fun computeIsBlockedBySystemUi(): Boolean {
        val winList = runCatching { windows }.getOrNull() ?: return false
        if (winList.isEmpty()) return false

        val screenH = resources.displayMetrics.heightPixels
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val sbHeight = if (resId > 0) resources.getDimensionPixelSize(resId) else (32 * resources.displayMetrics.density).toInt()
        val rect = Rect()

        var hasStatusBar = false
        var hasShadeOrFullscreenSystem = false

        for (w in winList) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            val title = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) w.title?.toString() ?: "" else ""
            if (title.contains("oneui.livenotif", ignoreCase = true)) continue

            w.getBoundsInScreen(rect)
            // StatusBar sits at top=0 with small height (<= 2.5x statusBarHeight)
            if (rect.top <= 4 && rect.height() in 1..(sbHeight * 5 / 2)) {
                hasStatusBar = true
            }
            // NotificationShade / Quick Panel / Keyguard is a large TYPE_SYSTEM window
            if (rect.height() > screenH / 3 && rect.width() > resources.displayMetrics.widthPixels / 2) {
                hasShadeOrFullscreenSystem = true
            }
        }

        // Hide when Quick Panel / Notification Shade is open OR when StatusBar is hidden (fullscreen app)
        return hasShadeOrFullscreenSystem || !hasStatusBar
    }

    companion object {
        @Volatile
        var instance: LiveAccessibilityService? = null
            private set

        @Volatile
        var isBlockedBySystemUi: Boolean = false
            private set

        @Volatile
        var onConnectedCallback: (() -> Unit)? = null

        @Volatile
        var onSystemUiChangedCallback: ((Boolean) -> Unit)? = null
    }
}
