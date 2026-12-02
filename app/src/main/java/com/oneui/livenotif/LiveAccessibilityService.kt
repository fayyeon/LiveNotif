package com.oneui.livenotif

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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
        val newClock = if (!blocked) findStatusBarClockBounds() else null
        if (newClock != null) {
            clockBounds = newClock
        }
        if (blocked != isBlockedBySystemUi || newClock != null) {
            isBlockedBySystemUi = blocked
            onSystemUiChangedCallback?.invoke(blocked)
        }
    }

    private fun findStatusBarClockBounds(): Rect? {
        val winList = runCatching { windows }.getOrNull() ?: return null
        val screenW = resources.displayMetrics.widthPixels
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val sbHeight = if (resId > 0) resources.getDimensionPixelSize(resId) else (32 * resources.displayMetrics.density).toInt()
        val winRect = Rect()

        for (w in winList) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            w.getBoundsInScreen(winRect)
            if (winRect.top > 4 || winRect.height() !in 1..(sbHeight * 5 / 2)) continue
            val root = runCatching { w.root }.getOrNull() ?: continue
            val found = findClockNode(root, screenW)
            if (found != null) return found
        }
        return null
    }

    private fun findClockNode(node: AccessibilityNodeInfo, screenW: Int): Rect? {
        for (id in CLOCK_VIEW_IDS) {
            val matches = runCatching { node.findAccessibilityNodeInfosByViewId(id) }.getOrNull()
            val match = matches?.firstOrNull()
            if (match != null) {
                val r = Rect()
                match.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0 && r.left < screenW / 2) return r
            }
        }
        return searchClockTextNode(node, screenW, depth = 0)
    }

    private fun searchClockTextNode(node: AccessibilityNodeInfo, screenW: Int, depth: Int): Rect? {
        if (depth > 8) return null
        val text = node.text?.toString()
        if (text != null && CLOCK_REGEX.containsMatchIn(text)) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0 && r.left < screenW / 2) return r
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = searchClockTextNode(child, screenW, depth + 1)
            if (found != null) return found
        }
        return null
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
        private val CLOCK_VIEW_IDS = listOf(
            "com.android.systemui:id/clock",
            "com.android.systemui:id/left_clock",
            "com.android.systemui:id/status_bar_clock",
        )
        private val CLOCK_REGEX = Regex("""\b\d{1,2}:\d{2}\b""")

        @Volatile
        var instance: LiveAccessibilityService? = null
            private set

        @Volatile
        var isBlockedBySystemUi: Boolean = false
            private set

        @Volatile
        var clockBounds: Rect? = null
            private set

        @Volatile
        var onConnectedCallback: (() -> Unit)? = null

        @Volatile
        var onSystemUiChangedCallback: ((Boolean) -> Unit)? = null
    }
}
