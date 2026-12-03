package com.fayyeon.livenotif

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

internal data class LiveMediaState(
    val packageName: String,
    val title: String,
    val artist: String,
    val outputDevice: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val albumArt: Bitmap?,
    val appIcon: Drawable?,
    val isLiked: Boolean,
    val hasShuffle: Boolean,
    val isShuffled: Boolean,
)

internal class LiveOverlayController(
    private val context: Context,
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onLike: () -> Unit,
    private val onShuffle: () -> Unit,
    private val onOpenApp: () -> Unit,
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var pillView: View? = null
    private var pillWm: WindowManager? = null
    private var pillBg: GradientDrawable? = null
    private var pillIcon: ImageView? = null
    private var pillTitle: TextView? = null

    private var cardWrapper: FrameLayout? = null
    private var cardWm: WindowManager? = null
    private var cardBgImage: ImageView? = null
    private var cardOutputText: TextView? = null
    private var cardTitle: TextView? = null
    private var cardArtist: TextView? = null
    private var cardSeekBar: WavySeekBarView? = null
    private var cardTimePos: TextView? = null
    private var cardTimeDur: TextView? = null
    private var btnShuffle: ImageView? = null
    private var btnPlayPause: ImageView? = null
    private var btnLike: ImageView? = null

    private var isExpanded = false
    private var isCollapsing = false
    private var isBlockedBySystemUi = false
    private var expandedAtMs = 0L
    private var currentState: LiveMediaState? = null
    private var lastArtBitmap: Bitmap? = null
    private var lastPillColor: Int = 0xEB5E5822.toInt()
    private var lastAccentColor: Int = 0xFFE6D839.toInt()
    private var lastBlurredArt: Bitmap? = null

    private val expandInterpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
    private val collapseInterpolator = PathInterpolator(0.4f, 0.0f, 0.2f, 1.0f)

    private fun dp(value: Float): Int = (value * density + 0.5f).toInt()

    private fun statusBarHeight(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(28f)
    }

    fun setBlockedBySystemUi(blocked: Boolean) {
        if (isBlockedBySystemUi != blocked) {
            isBlockedBySystemUi = blocked
            if (blocked) {
                hideAll()
            } else {
                currentState?.let { update(it) }
            }
            return
        }
        if (!blocked && !isExpanded && pillView != null) {
            updatePillPlacement()
        }
    }

    fun update(state: LiveMediaState?) {
        currentState = state
        val hasAccessibility = LiveAccessibilityService.instance != null
        if (state == null || isBlockedBySystemUi || (!hasAccessibility && !Settings.canDrawOverlays(context))) {
            hideAll()
            return
        }

        if (state.albumArt !== lastArtBitmap) {
            lastArtBitmap = state.albumArt
            val (pillColor, accentColor) = ColorUtils.extractColors(state.albumArt)
            lastPillColor = pillColor
            lastAccentColor = accentColor
            lastBlurredArt = state.albumArt?.let { ColorUtils.blurBitmap(it) }
        }

        if (isExpanded) {
            ensureCardAttached(animate = false)
            bindCard(state)
        } else {
            removeCard()
            ensurePillAttached(animate = pillView == null)
            bindPill(state)
        }
    }

    fun updatePositionOnly(positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        if (!isExpanded || cardWrapper == null) return
        cardSeekBar?.setProgress(positionMs, durationMs, isPlaying)
        cardTimePos?.text = formatTime(positionMs)
        cardTimeDur?.text = formatTime(durationMs)
    }

    fun hideAll() {
        isExpanded = false
        isCollapsing = false
        removePill()
        removeCard()
    }

    private fun expand() {
        val state = currentState ?: return
        if (isExpanded) return
        isExpanded = true
        isCollapsing = false
        expandedAtMs = SystemClock.elapsedRealtime()
        pillView?.animate()?.cancel()
        pillView?.animate()
            ?.alpha(0f)
            ?.scaleX(0.85f)
            ?.scaleY(0.85f)
            ?.setDuration(110L)
            ?.withEndAction { removePill() }
            ?.start() ?: removePill()
        ensureCardAttached(animate = true)
        bindCard(state)
    }

    private fun collapse() {
        if (!isExpanded || isCollapsing) return
        isExpanded = false
        isCollapsing = true
        val wrapper = cardWrapper
        val card = wrapper?.getChildAt(0)
        if (card != null) {
            card.animate().cancel()
            card.pivotX = dp(72f).toFloat()
            card.pivotY = 0f
            card.animate()
                .alpha(0f)
                .scaleX(0.24f)
                .scaleY(0.16f)
                .translationY(-dp(12f).toFloat())
                .setDuration(240L)
                .setInterpolator(collapseInterpolator)
                .withEndAction {
                    isCollapsing = false
                    removeCard()
                    if (!isBlockedBySystemUi) {
                        currentState?.let { state ->
                            ensurePillAttached(animate = true)
                            bindPill(state)
                        }
                    }
                }
                .start()
        } else {
            isCollapsing = false
            removeCard()
            if (!isBlockedBySystemUi) {
                currentState?.let { state ->
                    ensurePillAttached(animate = true)
                    bindPill(state)
                }
            }
        }
    }

    private fun ensurePillAttached(animate: Boolean = false) {
        if (pillView != null) return

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(11f).toFloat()
            setColor(lastPillColor)
            setStroke(dp(0.75f), 0x33FFFFFF)
        }
        pillBg = bg

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(5f), dp(2f), dp(8f), dp(2f))
        }

        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_music_note)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        pillIcon = icon
        container.addView(icon, LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
            marginEnd = dp(4f)
        })

        val title = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(82f)
        }
        pillTitle = title
        container.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        container.setOnClickListener { expand() }

        val acc = LiveAccessibilityService.instance
        val targetWm = (acc?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: wm
        val windowType =
            if (acc != null) {
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            }

        val sbHeight = statusBarHeight()
        val pillHeight = dp(21f)
        val (pillX, pillY, maxTitleW) = computePillPlacement(sbHeight, pillHeight, acc != null)
        title.maxWidth = maxTitleW

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            pillHeight,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pillX
            y = pillY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching {
            targetWm.addView(container, params)
            pillView = container
            pillWm = targetWm
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                container.setOnApplyWindowInsetsListener { v, insets ->
                    updatePillPlacementFromCutout(v, insets)
                    insets
                }
            }
            if (animate) {
                container.alpha = 0f
                container.scaleX = 0.8f
                container.scaleY = 0.8f
                container.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(expandInterpolator)
                    .start()
            }
        }
    }

    private fun computePillPlacement(
        sbHeight: Int,
        pillHeight: Int,
        aboveStatusBar: Boolean,
        cutout: android.view.DisplayCutout? = null,
    ): Triple<Int, Int, Int> {
        val screenW = context.resources.displayMetrics.widthPixels
        val clockRect = LiveAccessibilityService.clockBounds
        var pillX = if (clockRect != null) {
            clockRect.right + dp(6f)
        } else {
            val leftCutoutRight =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cutout != null) {
                    cutout.boundingRects
                        .filter { it.left < screenW / 4 && it.top < sbHeight * 2 }
                        .maxOfOrNull { it.right } ?: 0
                } else {
                    0
                }
            val baseStart = if (leftCutoutRight > 0) leftCutoutRight + dp(8f) else dp(16f)
            baseStart + dp(46f)
        }

        val pillY =
            if (!aboveStatusBar) {
                sbHeight + dp(2f)
            } else if (clockRect != null) {
                (clockRect.centerY() - pillHeight / 2).coerceAtLeast(dp(2f))
            } else {
                ((sbHeight - pillHeight) / 2).coerceAtLeast(dp(3f))
            }

        val centerCutoutLeft =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cutout != null) {
                cutout.boundingRects
                    .filter { it.left >= screenW / 4 && it.right <= (screenW * 3) / 4 && it.top < sbHeight * 2 }
                    .minOfOrNull { it.left }
            } else {
                null
            }
        val availableRight = (centerCutoutLeft ?: (screenW / 2)) - dp(26f)
        val maxTitleW = (availableRight - pillX).coerceIn(dp(42f), dp(96f))
        return Triple(pillX, pillY, maxTitleW)
    }

    private fun updatePillPlacement(cutout: android.view.DisplayCutout? = null) {
        val view = pillView ?: return
        val targetWm = pillWm ?: wm
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        val sbHeight = statusBarHeight()
        val pillHeight = dp(21f)
        val effectiveCutout = cutout ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) view.rootWindowInsets?.displayCutout else null
        val (pillX, pillY, maxTitleW) = computePillPlacement(
            sbHeight = sbHeight,
            pillHeight = pillHeight,
            aboveStatusBar = LiveAccessibilityService.instance != null,
            cutout = effectiveCutout,
        )
        pillTitle?.maxWidth = maxTitleW
        if (lp.x != pillX || lp.y != pillY) {
            lp.x = pillX
            lp.y = pillY
            runCatching { targetWm.updateViewLayout(view, lp) }
        }
    }

    private fun updatePillPlacementFromCutout(view: View, insets: android.view.WindowInsets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            updatePillPlacement(insets.displayCutout)
        }
    }

    private fun bindPill(state: LiveMediaState) {
        pillBg?.setColor(lastPillColor)
        pillTitle?.text = state.title.ifBlank { state.artist }
        if (state.appIcon != null) {
            pillIcon?.setImageDrawable(state.appIcon)
        } else {
            pillIcon?.setImageResource(R.drawable.ic_music_note)
        }
    }

    private fun removePill() {
        val targetWm = pillWm ?: wm
        pillView?.let { runCatching { targetWm.removeViewImmediate(it) } }
        pillView = null
        pillWm = null
    }

    private fun ensureCardAttached(animate: Boolean = false) {
        if (cardWrapper != null) return

        var downY = 0f
        val wrapper = object : FrameLayout(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    collapse()
                    return true
                }
                return super.onTouchEvent(event)
            }

            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> downY = ev.rawY
                    MotionEvent.ACTION_MOVE -> {
                        if (downY - ev.rawY > dp(36f)) {
                            collapse()
                            return true
                        }
                    }
                }
                return super.onInterceptTouchEvent(ev)
            }
        }

        val card = FrameLayout(context).apply {
            isClickable = true
            elevation = dp(14f).toFloat()
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(24f).toFloat())
                }
            }
            setBackgroundColor(0xFF202024.toInt())
        }

        val bgImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        cardBgImage = bgImg
        card.addView(bgImg, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val scrim = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x66000000, 0x99000000.toInt()),
            )
        }
        card.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(12f))
        }

        // Output device badge
        val outputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val outputIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_speaker)
            alpha = 0.85f
        }
        outputRow.addView(outputIcon, LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
            marginEnd = dp(5f)
        })
        val outputText = TextView(context).apply {
            setTextColor(0xE6FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
        }
        cardOutputText = outputText
        outputRow.addView(outputText)
        content.addView(outputRow)

        // Title & artist (only tapping title after expand settle opens the app)
        val infoArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val title = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener {
                if (SystemClock.elapsedRealtime() - expandedAtMs > 400L) {
                    collapse()
                    onOpenApp()
                }
            }
        }
        cardTitle = title
        infoArea.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8f) })

        val artist = TextView(context).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        cardArtist = artist
        infoArea.addView(artist, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(1f) })
        content.addView(infoArea)

        // Wavy seekbar
        val seekBar = WavySeekBarView(context).apply {
            onSeekListener = onSeekTo
        }
        cardSeekBar = seekBar
        content.addView(seekBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(22f),
        ).apply { topMargin = dp(8f) })

        // Timestamps
        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val timePos = TextView(context).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        cardTimePos = timePos
        val timeSpacer = View(context)
        val timeDur = TextView(context).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        cardTimeDur = timeDur
        timeRow.addView(timePos)
        timeRow.addView(timeSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        timeRow.addView(timeDur)
        content.addView(timeRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        // Transport controls row
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeControlButton(iconRes: Int, sizeDp: Float, onClick: () -> Unit): ImageView =
            ImageView(context).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = dp((44f - sizeDp) / 2f)
                setPadding(pad, pad, pad, pad)
                setOnClickListener { onClick() }
            }

        val shuffleBtn = makeControlButton(R.drawable.ic_shuffle, 20f) { onShuffle() }
        val prevBtn = makeControlButton(R.drawable.ic_prev, 26f) { onPrevious() }
        val playPauseBtn = makeControlButton(R.drawable.ic_pause, 30f) { onPlayPause() }
        val nextBtn = makeControlButton(R.drawable.ic_next, 26f) { onNext() }
        val likeBtn = makeControlButton(R.drawable.ic_thumb_up, 20f) { onLike() }

        btnShuffle = shuffleBtn
        btnPlayPause = playPauseBtn
        btnLike = likeBtn

        val btnLp = { LinearLayout.LayoutParams(0, dp(42f), 1f) }
        controls.addView(shuffleBtn, btnLp())
        controls.addView(prevBtn, btnLp())
        controls.addView(playPauseBtn, btnLp())
        controls.addView(nextBtn, btnLp())
        controls.addView(likeBtn, btnLp())

        content.addView(controls, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4f) })

        card.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        val cardHeight = dp(172f)
        wrapper.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            cardHeight,
        ).apply {
            leftMargin = dp(12f)
            rightMargin = dp(12f)
            bottomMargin = dp(14f)
        })

        val acc = LiveAccessibilityService.instance
        val targetWm = (acc?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: wm
        val windowType =
            if (acc != null) {
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            cardHeight + dp(16f),
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.FILL_HORIZONTAL
            y = statusBarHeight() + dp(6f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching {
            targetWm.addView(wrapper, params)
            cardWrapper = wrapper
            cardWm = targetWm
            if (animate) {
                card.alpha = 0f
                card.scaleX = 0.24f
                card.scaleY = 0.16f
                card.translationY = -dp(12f).toFloat()
                card.pivotX = dp(72f).toFloat()
                card.pivotY = 0f
                card.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(320L)
                    .setInterpolator(expandInterpolator)
                    .start()
            }
        }
    }

    private fun bindCard(state: LiveMediaState) {
        if (lastBlurredArt != null) {
            cardBgImage?.setImageBitmap(lastBlurredArt)
        } else {
            cardBgImage?.setImageDrawable(null)
        }
        cardOutputText?.text = state.outputDevice
        cardTitle?.text = state.title
        cardArtist?.text = state.artist
        cardSeekBar?.setAccentColor(lastAccentColor)
        cardSeekBar?.setProgress(state.positionMs, state.durationMs, state.isPlaying)
        cardTimePos?.text = formatTime(state.positionMs)
        cardTimeDur?.text = formatTime(state.durationMs)
        btnPlayPause?.setImageResource(if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        btnLike?.setImageResource(if (state.isLiked) R.drawable.ic_thumb_up_filled else R.drawable.ic_thumb_up)
        btnShuffle?.alpha = if (!state.hasShuffle) 0.45f else if (state.isShuffled) 1f else 0.72f
    }

    private fun removeCard() {
        val targetWm = cardWm ?: wm
        cardWrapper?.let { runCatching { targetWm.removeViewImmediate(it) } }
        cardWrapper = null
        cardWm = null
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "%02d:%02d".format(min, sec)
    }
}
