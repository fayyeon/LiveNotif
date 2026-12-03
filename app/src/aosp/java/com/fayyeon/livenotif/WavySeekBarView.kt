package com.fayyeon.livenotif

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * AOSP SystemUI SquigglyProgress-style animated media seekbar.
 * Draws a crisp white animated sine wave for the played portion, a vertical pill thumb,
 * and a straight translucent track for the unplayed portion.
 */
internal class WavySeekBarView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
        color = 0xFFFFFFFF.toInt()
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f * density
        color = 0x66FFFFFF
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }

    private val wavePath = Path()

    private var durationMs: Long = 0L
    private var positionMs: Long = 0L
    private var isPlaying: Boolean = false
    private var isDragging: Boolean = false
    private var phase: Float = 0f
    private var amplitudeFraction: Float = 0f

    var onSeekListener: ((Long) -> Unit)? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val targetAmp = if (isPlaying && !isDragging) 1f else 0f
            amplitudeFraction += (targetAmp - amplitudeFraction) * 0.25f
            if (isPlaying) {
                phase = (phase + 0.14f) % (2f * PI.toFloat())
            }
            invalidate()
            if (isPlaying || amplitudeFraction > 0.02f) {
                postDelayed(this, 33L)
            }
        }
    }

    fun setProgress(positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        this.durationMs = durationMs.coerceAtLeast(0L)
        if (!isDragging) {
            this.positionMs = positionMs.coerceIn(0L, this.durationMs.coerceAtLeast(1L))
        }
        val wasPlaying = this.isPlaying
        this.isPlaying = isPlaying
        if (isPlaying && !wasPlaying) {
            removeCallbacks(tickRunnable)
            post(tickRunnable)
        } else {
            if (!isPlaying && amplitudeFraction > 0.02f) {
                removeCallbacks(tickRunnable)
                post(tickRunnable)
            }
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isPlaying) post(tickRunnable)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tickRunnable)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = 6f * density
        val usableW = (w - pad * 2f).coerceAtLeast(1f)
        val cy = h / 2f

        val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val thumbX = pad + usableW * fraction

        // Unplayed straight track
        if (thumbX < w - pad) {
            canvas.drawLine(thumbX + 3f * density, cy, w - pad, cy, trackPaint)
        }

        // Played AOSP squiggly wave
        if (thumbX > pad) {
            val amp = 3.2f * density * amplitudeFraction
            val wavelength = 22f * density
            wavePath.reset()
            wavePath.moveTo(pad, cy + amp * sin(phase))
            var x = pad + 2f * density
            while (x <= thumbX) {
                val angle = phase + ((x - pad) / wavelength) * (2f * PI.toFloat())
                wavePath.lineTo(x, cy + amp * sin(angle))
                x += 2f * density
            }
            val endAngle = phase + ((thumbX - pad) / wavelength) * (2f * PI.toFloat())
            wavePath.lineTo(thumbX, cy + amp * sin(endAngle))
            canvas.drawPath(wavePath, activePaint)
        }

        // Vertical rounded-pill thumb
        val thumbHalfW = 1.6f * density
        val thumbHalfH = 6.5f * density
        canvas.drawRoundRect(
            thumbX - thumbHalfW,
            cy - thumbHalfH,
            thumbX + thumbHalfW,
            cy + thumbHalfH,
            thumbHalfW,
            thumbHalfW,
            thumbPaint,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs <= 0L) {
            return event.actionMasked == MotionEvent.ACTION_DOWN ||
                event.actionMasked == MotionEvent.ACTION_MOVE ||
                event.actionMasked == MotionEvent.ACTION_UP
        }
        val pad = 6f * density
        val usableW = (width.toFloat() - pad * 2f).coerceAtLeast(1f)
        val fraction = ((event.x - pad) / usableW).coerceIn(0f, 1f)
        val newPos = (durationMs * fraction).toLong()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                positionMs = newPos
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                positionMs = newPos
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                isDragging = false
                positionMs = newPos
                onSeekListener?.invoke(newPos)
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
