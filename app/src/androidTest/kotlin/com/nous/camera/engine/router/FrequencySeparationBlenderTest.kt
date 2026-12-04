package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import com.nous.camera.engine.analyzer.PurePixelMetrics
import kotlin.math.pow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class FrequencySeparationBlenderTest {

    @Test
    fun fuse_preservesTonalLowFrequencyAndTransfersSynthHighFrequency() = runTest {
        val w = 64
        val h = 64

        // Tonal image: smooth gradient (low frequency only)
        val tonal = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val v = (128 + (x * 127 / w)).toInt()
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        // Synth image: same gradient + high-frequency checkerboard pattern
        val synth = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val base = (128 + (x * 127 / w)).toInt()
            val pattern = if ((x / 4 + y / 4) % 2 == 0) 32 else -32
            val v = (base + pattern).coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val tonalBmp = createBitmap(tonal, w, h)
        val synthBmp = createBitmap(synth, w, h)

        // Gain map: 1.0 on left half (apply synth detail), 0.0 on right half (keep tonal)
        val gainMap = FloatArray(w * h) { idx ->
            val x = idx % w
            if (x < w / 2) 1f else 0f
        }

        val fusedBmp = FrequencySeparationBlender.fuse(
            tonal = tonalBmp,
            synth = synthBmp,
            gainMap = gainMap,
            width = w,
            height = h,
        )

        val fusedPixels = IntArray(w * h)
        fusedBmp.getPixels(fusedPixels, 0, w, 0, 0, w, h)

        // Right half (gain=0): should match tonal (low frequency preserved)
        val rightHalfTonal = tonal.slice(w * h / 2 until w * h)
        val rightHalfFused = fusedPixels.slice(w * h / 2 until w * h)
        val rightDiff = rightHalfTonal.zip(rightHalfFused).map { (a, b) -> pixelDiff(a, b) }.average()
        assertThat(rightDiff).isLessThan(5.0) // Low frequency preserved

        // Left half (gain=1): should have higher frequency content than tonal
        val leftHalfFused = fusedPixels.slice(0 until w * h / 2).toIntArray()
        val leftHalfTonal = tonal.slice(0 until w * h / 2).toIntArray()
        val fusedLaplacian = computeLaplacianVariance(leftHalfFused, w / 2, h)
        val tonalLaplacian = computeLaplacianVariance(leftHalfTonal, w / 2, h)
        assertThat(fusedLaplacian).isGreaterThan(tonalLaplacian) // High frequency transferred

        tonalBmp.recycle()
        synthBmp.recycle()
        fusedBmp.recycle()
    }

    @Test
    fun fuse_gainMapZero_returnsTonalUnchanged() = runTest {
        val w = 32
        val h = 32
        val tonal = IntArray(w * h) { (0xFF shl 24) or (100 shl 16) or (120 shl 8) or 140 }
        val synth = IntArray(w * h) { (0xFF shl 24) or (200 shl 16) or (50 shl 8) or 80 }
        val gainMap = FloatArray(w * h) { 0f }

        val tonalBmp = createBitmap(tonal, w, h)
        val synthBmp = createBitmap(synth, w, h)

        val fusedBmp = FrequencySeparationBlender.fuse(
            tonal = tonalBmp,
            synth = synthBmp,
            gainMap = gainMap,
            width = w,
            height = h,
        )

        val fusedPixels = IntArray(w * h)
        fusedBmp.getPixels(fusedPixels, 0, w, 0, 0, w, h)

        // With gain=0 everywhere, fused should equal tonal (low frequency only)
        for (i in fusedPixels.indices) {
            assertThat(fusedPixels[i]).isEqualTo(tonal[i])
        }

        tonalBmp.recycle()
        synthBmp.recycle()
        fusedBmp.recycle()
    }

    @Test
    fun fuse_gainMapOne_returnsSynthDetailOnTonalBase() = runTest {
        val w = 32
        val h = 32
        val tonal = IntArray(w * h) { (0xFF shl 24) or (100 shl 16) or (120 shl 8) or 140 }
        val synth = IntArray(w * h) { (0xFF shl 24) or (200 shl 16) or (50 shl 8) or 80 }
        val gainMap = FloatArray(w * h) { 1f }

        val tonalBmp = createBitmap(tonal, w, h)
        val synthBmp = createBitmap(synth, w, h)

        val fusedBmp = FrequencySeparationBlender.fuse(
            tonal = tonalBmp,
            synth = synthBmp,
            gainMap = gainMap,
            width = w,
            height = h,
        )

        val fusedPixels = IntArray(w * h)
        fusedBmp.getPixels(fusedPixels, 0, w, 0, 0, w, h)

        // With gain=1 everywhere, fused should be tonal low-freq + synth high-freq
        // Since both are flat colors, result should be close to tonal (no high freq to transfer)
        val avgFused = fusedPixels.map { PurePixelMetrics.rec709Luminance(it) }.average()
        val avgTonal = tonal.map { PurePixelMetrics.rec709Luminance(it) }.average()
        assertThat(Math.abs(avgFused - avgTonal)).isLessThan(2.0)

        tonalBmp.recycle()
        synthBmp.recycle()
        fusedBmp.recycle()
    }

    private fun createBitmap(pixels: IntArray, w: Int, h: Int): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun pixelDiff(a: Int, b: Int): Double {
        val ar = ((a ushr 16) and 0xFF).toDouble()
        val ag = ((a ushr 8) and 0xFF).toDouble()
        val ab = (a and 0xFF).toDouble()
        val br = ((b ushr 16) and 0xFF).toDouble()
        val bg = ((b ushr 8) and 0xFF).toDouble()
        val bb = (b and 0xFF).toDouble()
        return Math.sqrt((ar - br).pow(2) + (ag - bg).pow(2) + (ab - bb).pow(2))
    }

    private fun computeLaplacianVariance(pixels: IntArray, w: Int, h: Int): Double {
        val luma = DoubleArray(pixels.size) { PurePixelMetrics.rec709Luminance(pixels[it]).toDouble() }
        var sum = 0.0
        var count = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                val laplacian = 4 * luma[idx] - luma[idx - 1] - luma[idx + 1] - luma[idx - w] - luma[idx + w]
                sum += laplacian * laplacian
                count++
            }
        }
        return if (count > 0) sum / count else 0.0
    }
}
