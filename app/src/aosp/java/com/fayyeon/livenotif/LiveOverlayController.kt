package com.fayyeon.livenotif

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.PorterDuff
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

internal data class LiveMediaState(
    val packageName: String,
    val title: String,
    val artist: String,
    val outputDevice: String,
    val outputDeviceType: OutputDeviceType,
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
    private val onOpenOutputSwitcher: () -> Unit,
    private val onTimerPauseResume: () -> Unit,
    private val onTimerStopReset: () -> Unit,
    private val onTimerOpenApp: () -> Unit,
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
    private var cardScrim: View? = null
    private var cardAppIcon: ImageView? = null
    private var cardOutputChipBg: GradientDrawable? = null
    private var cardOutputIcon: ImageView? = null
    private var cardOutputText: TextView? = null
    private var cardTitle: TextView? = null
    private var cardArtist: TextView? = null
    private var cardPlayFabBg: GradientDrawable? = null
    private var btnPlayPause: ImageView? = null
    private var cardSeekBar: WavySeekBarView? = null
    private var btnShuffle: ImageView? = null
    private var btnLike: ImageView? = null

    private var mediaContentGroup: LinearLayout? = null
    private var timerContentGroup: LinearLayout? = null
    private var timerTimeText: TextView? = null
    private var timerSubText: TextView? = null
    private var timerPauseBtn: ImageView? = null

    private var isExpanded = false
    private var isCollapsing = false
    private var isBlockedBySystemUi = false
    private var expandedAtMs = 0L
    private var currentState: LiveMediaState? = null
    private var currentTimer: LiveTimerState? = null
    private var lastArtBitmap: Bitmap? = null
    private var lastPalette = ColorUtils.extractMaterialYou(null)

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
                if (currentState != null || currentTimer != null) {
                    update(currentState, currentTimer)
                }
            }
            return
        }
        if (!blocked && !isExpanded && pillView != null) {
            updatePillPlacement()
        }
    }

    fun update(state: LiveMediaState?, timer: LiveTimerState? = currentTimer) {
        currentState = state
        currentTimer = timer
        val hasAccessibility = LiveAccessibilityService.instance != null
        if ((state == null && timer == null) || isBlockedBySystemUi || (!hasAccessibility && !Settings.canDrawOverlays(context))) {
            hideAll()
            return
        }

        if (state != null && state.albumArt !== lastArtBitmap) {
            lastArtBitmap = state.albumArt
            lastPalette = ColorUtils.extractMaterialYou(state.albumArt)
        }

        if (isExpanded) {
            ensureCardAttached(animate = false)
            if (state != null) bindCard(state) else if (timer != null) bindTimerCard(timer)
        } else {
            removeCard()
            ensurePillAttached(animate = pillView == null)
            if (state != null) bindPill(state) else if (timer != null) bindTimerPill(timer)
        }
    }

    fun updateTimerTick(timer: LiveTimerState) {
        currentTimer = timer
        if (currentState != null) return
        if (isExpanded) {
            timerTimeText?.text = formatTimerText(timer)
        } else {
            pillTitle?.text = formatTimerText(timer)
        }
    }

    fun updatePositionOnly(positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        if (!isExpanded || cardWrapper == null) return
        cardSeekBar?.setProgress(positionMs, durationMs, isPlaying)
    }

    fun hideAll() {
        isExpanded = false
        isCollapsing = false
        removePill()
        removeCard()
    }

    private fun expand() {
        val state = currentState
        val timer = currentTimer
        if (state == null && timer == null) return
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
        if (state != null) bindCard(state) else if (timer != null) bindTimerCard(timer)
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
                        val s = currentState
                        val t = currentTimer
                        if (s != null) {
                            ensurePillAttached(animate = true)
                            bindPill(s)
                        } else if (t != null) {
                            ensurePillAttached(animate = true)
                            bindTimerPill(t)
                        }
                    }
                }
                .start()
        } else {
            isCollapsing = false
            removeCard()
            if (!isBlockedBySystemUi) {
                val s = currentState
                val t = currentTimer
                if (s != null) {
                    ensurePillAttached(animate = true)
                    bindPill(s)
                } else if (t != null) {
                    ensurePillAttached(animate = true)
                    bindTimerPill(t)
                }
            }
        }
    }

    private fun ensurePillAttached(animate: Boolean = false) {
        if (pillView != null) return

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(11f).toFloat()
            setColor(lastPalette.pillColor)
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
        val pillX = if (clockRect != null) {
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
        pillBg?.setColor(lastPalette.pillColor)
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
                    outline.setRoundRect(0, 0, view.width, view.height, dp(26f).toFloat())
                }
            }
            setBackgroundColor(lastPalette.scrimTint)
        }

        // Crisp, full-bleed album art background (unblurred, like AOSP)
        val bgImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        cardBgImage = bgImg
        card.addView(bgImg, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        // AOSP-style tinted gradient scrim (darker on left for text, revealing artwork in center/right)
        val scrim = View(context)
        cardScrim = scrim
        card.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(12f))
        }
        mediaContentGroup = content

        // Top row: Circular app icon (left) + Pastel Output Switcher Chip (right)
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val appIconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_music_note)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        cardAppIcon = appIconView
        topRow.addView(appIconView, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        topRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

        val chipBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f).toFloat()
            setColor(lastPalette.pastelAccent)
        }
        cardOutputChipBg = chipBg
        val outputChip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = chipBg
            setPadding(dp(9f), dp(4f), dp(10f), dp(4f))
            setOnClickListener {
                collapse()
                onOpenOutputSwitcher()
            }
        }
        val outputIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_speaker)
            setColorFilter(lastPalette.onAccent, PorterDuff.Mode.SRC_IN)
        }
        cardOutputIcon = outputIcon
        outputChip.addView(outputIcon, LinearLayout.LayoutParams(dp(13f), dp(13f)).apply {
            marginEnd = dp(4f)
        })
        val outputText = TextView(context).apply {
            setTextColor(lastPalette.onAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(120f)
        }
        cardOutputText = outputText
        outputChip.addView(outputText)
        topRow.addView(outputChip)
        content.addView(topRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        content.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))

        // Middle row: Title & Artist (left) + Material You Play/Pause FAB (right)
        val middleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val infoArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setOnClickListener {
                if (SystemClock.elapsedRealtime() - expandedAtMs > 180L) {
                    collapse()
                    onOpenApp()
                }
            }
        }
        val title = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        cardTitle = title
        infoArea.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        val artist = TextView(context).apply {
            setTextColor(0xD8FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        cardArtist = artist
        infoArea.addView(artist, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(1f) })

        middleRow.addView(infoArea, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12f)
        })

        val fabBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16f).toFloat()
            setColor(lastPalette.pastelAccent)
        }
        cardPlayFabBg = fabBg
        val playPauseBtn = ImageView(context).apply {
            background = fabBg
            setImageResource(R.drawable.ic_play)
            setColorFilter(lastPalette.onAccent, PorterDuff.Mode.SRC_IN)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(12f)
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onPlayPause() }
        }
        btnPlayPause = playPauseBtn
        middleRow.addView(playPauseBtn, LinearLayout.LayoutParams(dp(48f), dp(48f)))

        content.addView(middleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        // Bottom row: [Prev] [SquigglyProgress] [Next] [Like] [Shuffle]
        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionBtn(iconRes: Int, iconSizeDp: Float, onClick: () -> Unit): ImageView =
            ImageView(context).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = dp((34f - iconSizeDp) / 2f)
                setPadding(pad, pad, pad, pad)
                setOnClickListener { onClick() }
            }

        val prevBtn = makeActionBtn(R.drawable.ic_prev, 20f) { onPrevious() }
        val seekBar = WavySeekBarView(context).apply {
            onSeekListener = onSeekTo
        }
        cardSeekBar = seekBar
        val nextBtn = makeActionBtn(R.drawable.ic_next, 20f) { onNext() }
        val likeBtn = makeActionBtn(R.drawable.ic_thumb_up, 18f) { onLike() }
        val shuffleBtn = makeActionBtn(R.drawable.ic_shuffle, 18f) { onShuffle() }

        btnLike = likeBtn
        btnShuffle = shuffleBtn

        bottomRow.addView(prevBtn, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        bottomRow.addView(seekBar, LinearLayout.LayoutParams(0, dp(24f), 1f).apply {
            marginStart = dp(4f)
            marginEnd = dp(4f)
        })
        bottomRow.addView(nextBtn, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        bottomRow.addView(likeBtn, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        bottomRow.addView(shuffleBtn, LinearLayout.LayoutParams(dp(34f), dp(34f)))

        content.addView(bottomRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10f) })

        card.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        // Timer / Stopwatch content group (pic 3)
        val timerGroup = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            visibility = View.GONE
            setOnClickListener {
                if (SystemClock.elapsedRealtime() - expandedAtMs > 180L) {
                    collapse()
                    onTimerOpenApp()
                }
            }
        }
        timerContentGroup = timerGroup

        val timerCircleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF5B4FE9.toInt())
        }
        val timerBadge = ImageView(context).apply {
            background = timerCircleBg
            setImageResource(R.drawable.ic_timer)
            val pad = dp(9f)
            setPadding(pad, pad, pad, pad)
        }
        timerGroup.addView(timerBadge, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply {
            marginEnd = dp(12f)
        })

        val timerTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val tTime = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
        }
        timerTimeText = tTime
        val tSub = TextView(context).apply {
            setTextColor(0xB3FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        timerSubText = tSub
        timerTextCol.addView(tTime)
        timerTextCol.addView(tSub)
        timerGroup.addView(timerTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val tStop = ImageView(context).apply {
            setImageResource(R.drawable.ic_stop)
            val pad = dp(8f)
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onTimerStopReset() }
        }
        val tPause = ImageView(context).apply {
            setImageResource(R.drawable.ic_pause)
            val pad = dp(8f)
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onTimerPauseResume() }
        }
        timerPauseBtn = tPause
        timerGroup.addView(tStop, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        timerGroup.addView(tPause, LinearLayout.LayoutParams(dp(38f), dp(38f)))

        card.addView(timerGroup, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val cardHeight = if (currentState == null && currentTimer != null) dp(88f) else dp(172f)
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

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun outputIconRes(type: OutputDeviceType): Int = when (type) {
        OutputDeviceType.PHONE -> R.drawable.ic_speaker
        OutputDeviceType.HEADPHONES -> R.drawable.ic_headphones
        OutputDeviceType.EARBUDS -> R.drawable.ic_earbuds
        OutputDeviceType.LAPTOP -> R.drawable.ic_laptop
        OutputDeviceType.TV -> R.drawable.ic_tv
    }

    private fun bindCard(state: LiveMediaState) {
        mediaContentGroup?.visibility = View.VISIBLE
        timerContentGroup?.visibility = View.GONE
        if (state.albumArt != null) {
            cardBgImage?.setImageBitmap(state.albumArt)
        } else {
            cardBgImage?.setImageDrawable(null)
        }
        val tint = lastPalette.scrimTint
        cardScrim?.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                withAlpha(tint, 232),
                withAlpha(tint, 136),
                withAlpha(tint, 200),
            ),
        )
        if (state.appIcon != null) {
            cardAppIcon?.setImageDrawable(state.appIcon)
        } else {
            cardAppIcon?.setImageResource(R.drawable.ic_music_note)
        }

        cardOutputChipBg?.setColor(lastPalette.pastelAccent)
        cardOutputIcon?.setImageResource(outputIconRes(state.outputDeviceType))
        cardOutputIcon?.setColorFilter(lastPalette.onAccent, PorterDuff.Mode.SRC_IN)
        cardOutputText?.setTextColor(lastPalette.onAccent)
        cardOutputText?.text = state.outputDevice

        cardTitle?.text = state.title
        cardArtist?.text = state.artist

        cardPlayFabBg?.setColor(lastPalette.pastelAccent)
        cardPlayFabBg?.cornerRadius = dp(if (state.isPlaying) 24f else 16f).toFloat()
        btnPlayPause?.setImageResource(if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        btnPlayPause?.setColorFilter(lastPalette.onAccent, PorterDuff.Mode.SRC_IN)

        cardSeekBar?.setProgress(state.positionMs, state.durationMs, state.isPlaying)
        btnLike?.setImageResource(if (state.isLiked) R.drawable.ic_thumb_up_filled else R.drawable.ic_thumb_up)
        btnShuffle?.alpha = if (!state.hasShuffle) 0.45f else if (state.isShuffled) 1f else 0.72f
    }

    private fun bindTimerPill(timer: LiveTimerState) {
        pillBg?.setColor(0xEB5B4FE9.toInt())
        pillIcon?.setImageResource(R.drawable.ic_timer)
        pillTitle?.text = formatTimerText(timer)
    }

    private fun bindTimerCard(timer: LiveTimerState) {
        mediaContentGroup?.visibility = View.GONE
        timerContentGroup?.visibility = View.VISIBLE
        cardBgImage?.setImageDrawable(null)
        cardScrim?.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xFF25252C.toInt(), 0xFF25252C.toInt()),
        )
        timerTimeText?.text = formatTimerText(timer)
        timerSubText?.text = timer.subtitle.ifBlank { timer.title }
        timerPauseBtn?.setImageResource(if (timer.isPaused) R.drawable.ic_play else R.drawable.ic_pause)
    }

    private fun formatTimerText(timer: LiveTimerState): String {
        val now = System.currentTimeMillis()
        val diffMs = if (timer.isCountDown) {
            (timer.baseTimeMs - now).coerceAtLeast(0L)
        } else {
            (now - timer.baseTimeMs).coerceAtLeast(0L)
        }
        val totalSec = diffMs / 1000L
        val hrs = totalSec / 3600L
        val min = (totalSec % 3600L) / 60L
        val sec = totalSec % 60L
        return if (hrs > 0) "%d:%02d:%02d".format(hrs, min, sec) else "%02d:%02d".format(min, sec)
    }

    private fun removeCard() {
        val targetWm = cardWm ?: wm
        cardWrapper?.let { runCatching { targetWm.removeViewImmediate(it) } }
        cardWrapper = null
        cardWm = null
    }
}
