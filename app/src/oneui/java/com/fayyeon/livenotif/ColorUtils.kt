package com.fayyeon.livenotif

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

internal object ColorUtils {
    private const val DEFAULT_PILL_COLOR = 0xEB5E5822.toInt()
    private const val DEFAULT_ACCENT_COLOR = 0xFFE6D839.toInt()

    /**
     * Extracts (pillBackgroundColor, wavyAccentColor) from album art.
     */
    fun extractColors(bitmap: Bitmap?): Pair<Int, Int> {
        if (bitmap == null || bitmap.isRecycled) return DEFAULT_PILL_COLOR to DEFAULT_ACCENT_COLOR
        val scaled = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        var bestScore = -1f
        var bestHue = 52f
        var bestSat = 0.7f

        val hsv = FloatArray(3)
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val pixel = scaled.getPixel(x, y)
                if (Color.alpha(pixel) < 128) continue
                Color.colorToHSV(pixel, hsv)
                val sat = hsv[1]
                val value = hsv[2]
                // Prefer colorful, mid-to-bright pixels
                if (value < 0.15f || sat < 0.15f) continue
                val score = sat * 1.5f + value * 0.5f
                if (score > bestScore) {
                    bestScore = score
                    bestHue = hsv[0]
                    bestSat = sat
                }
            }
        }
        if (scaled !== bitmap) scaled.recycle()
        if (bestScore < 0f) return DEFAULT_PILL_COLOR to DEFAULT_ACCENT_COLOR

        val pillRgb = Color.HSVToColor(
            236,
            floatArrayOf(bestHue, min(0.75f, max(0.45f, bestSat)), 0.42f),
        )
        val accentRgb = Color.HSVToColor(
            255,
            floatArrayOf(bestHue, min(0.88f, max(0.55f, bestSat)), 0.92f),
        )
        return pillRgb to accentRgb
    }

    /**
     * Fast downscale-blur-upscale compatible with all Android versions (API 26+).
     */
    fun blurBitmap(source: Bitmap, targetWidth: Int = 180, targetHeight: Int = 100): Bitmap {
        val small = Bitmap.createScaledBitmap(source, 54, 30, true)
        val blurred = boxBlur(small, radius = 2)
        if (small !== source && small !== blurred) small.recycle()
        val out = Bitmap.createScaledBitmap(blurred, targetWidth, targetHeight, true)
        if (blurred !== out) blurred.recycle()
        return out
    }

    private fun boxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)

        for (pass in 0 until 2) {
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var r = 0
                    var g = 0
                    var b = 0
                    var count = 0
                    for (dx in -radius..radius) {
                        val nx = (x + dx).coerceIn(0, w - 1)
                        val c = pix[y * w + nx]
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                        count++
                    }
                    tmp[y * w + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
                }
            }
            for (x in 0 until w) {
                for (y in 0 until h) {
                    var r = 0
                    var g = 0
                    var b = 0
                    var count = 0
                    for (dy in -radius..radius) {
                        val ny = (y + dy).coerceIn(0, h - 1)
                        val c = tmp[ny * w + x]
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                        count++
                    }
                    pix[y * w + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
                }
            }
        }
        return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
    }
}
