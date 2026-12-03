package com.fayyeon.livenotif

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

internal data class MaterialYouPalette(
    val pillColor: Int,
    val pastelAccent: Int,
    val onAccent: Int,
    val scrimTint: Int,
)

internal object ColorUtils {
    private val DEFAULT_PALETTE = MaterialYouPalette(
        pillColor = 0xEB22384A.toInt(),
        pastelAccent = 0xFF9ECDF8.toInt(),
        onAccent = 0xFF0A1F33.toInt(),
        scrimTint = 0xFF152635.toInt(),
    )

    /**
     * Extracts a Material You palette (status-bar pill, pastel primary accent, dark on-accent,
     * and tinted dark scrim) from album art.
     */
    fun extractMaterialYou(bitmap: Bitmap?): MaterialYouPalette {
        if (bitmap == null || bitmap.isRecycled) return DEFAULT_PALETTE
        val scaled = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        var bestScore = -1f
        var bestHue = 208f
        var bestSat = 0.55f

        val hsv = FloatArray(3)
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val pixel = scaled.getPixel(x, y)
                if (Color.alpha(pixel) < 128) continue
                Color.colorToHSV(pixel, hsv)
                val sat = hsv[1]
                val value = hsv[2]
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
        if (bestScore < 0f) return DEFAULT_PALETTE

        val pillColor = Color.HSVToColor(
            236,
            floatArrayOf(bestHue, min(0.65f, max(0.35f, bestSat)), 0.34f),
        )
        val pastelAccent = Color.HSVToColor(
            255,
            floatArrayOf(bestHue, min(0.52f, max(0.30f, bestSat * 0.65f)), 0.96f),
        )
        val onAccent = Color.HSVToColor(
            255,
            floatArrayOf(bestHue, min(0.80f, max(0.50f, bestSat)), 0.18f),
        )
        val scrimTint = Color.HSVToColor(
            255,
            floatArrayOf(bestHue, min(0.45f, max(0.22f, bestSat * 0.55f)), 0.14f),
        )
        return MaterialYouPalette(
            pillColor = pillColor,
            pastelAccent = pastelAccent,
            onAccent = onAccent,
            scrimTint = scrimTint,
        )
    }
}
