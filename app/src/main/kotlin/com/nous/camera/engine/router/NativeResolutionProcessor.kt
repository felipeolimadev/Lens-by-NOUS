package com.nous.camera.engine.router

import android.graphics.Bitmap
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.engine.analyzer.PurePixelMetrics
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Pure Kotlin tile-based CLAHE operating strictly on CIE LAB L* channel,
 * used as fallback when OpenCV native JNI library is unavailable.
 */
object PureLabClahe {

    private const val GRID_X = 8
    private const val GRID_Y = 8
    private const val BINS = 256

    suspend fun applyInPlace(
        argb: IntArray,
        width: Int,
        height: Int,
        clipLimit: Float,
    ) {
        if (width < 16 || height < 16) return
        val total = width * height
        val lArray = FloatArray(total)
        val aArray = FloatArray(total)
        val bArray = FloatArray(total)

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val row = y * width
                for (x in 0 until width) {
                    val idx = row + x
                    val px = argb[idx]
                    val lab = PurePixelMetrics.rgbToLab(
                        (px ushr 16) and 0xFF,
                        (px ushr 8) and 0xFF,
                        px and 0xFF,
                    )
                    lArray[idx] = lab.l
                    aArray[idx] = lab.a
                    bArray[idx] = lab.b
                }
            }
        }

        val gridX = min(GRID_X, max(2, width / 16))
        val gridY = min(GRID_Y, max(2, height / 16))
        val tileW = max(1f, width.toFloat() / gridX)
        val tileH = max(1f, height.toFloat() / gridY)
        val cdfs = Array(gridY) { Array(gridX) { FloatArray(BINS) } }

        for (ty in 0 until gridY) {
            val y0 = (ty * tileH).toInt().coerceIn(0, height - 1)
            val y1 = ((ty + 1) * tileH).toInt().coerceIn(y0 + 1, height)
            for (tx in 0 until gridX) {
                val x0 = (tx * tileW).toInt().coerceIn(0, width - 1)
                val x1 = ((tx + 1) * tileW).toInt().coerceIn(x0 + 1, width)
                val hist = IntArray(BINS)
                var count = 0
                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        val bin = (lArray[row + x] * 2.55f).roundToInt().coerceIn(0, 255)
                        hist[bin]++
                        count++
                    }
                }
                if (count == 0) continue

                val limit = max(1, ((count.toFloat() / BINS) * clipLimit).roundToInt())
                var excess = 0
                for (b in 0 until BINS) {
                    if (hist[b] > limit) {
                        excess += hist[b] - limit
                        hist[b] = limit
                    }
                }
                val redist = excess / BINS
                val remainder = excess % BINS
                for (b in 0 until BINS) {
                    hist[b] += redist
                }
                if (remainder > 0) {
                    val step = BINS.toFloat() / remainder.toFloat()
                    for (r in 0 until remainder) {
                        val idx = (r * step).toInt().coerceIn(0, BINS - 1)
                        hist[idx]++
                    }
                }

                val cdf = cdfs[ty][tx]
                var running = 0
                for (b in 0 until BINS) {
                    running += hist[b]
                    cdf[b] = ((running.toFloat() / count) * 100f).coerceIn(0f, 100f)
                }
            }
        }

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val fy = ((y + 0.5f) / tileH - 0.5f).coerceIn(0f, (gridY - 1).toFloat())
                val ty0 = fy.toInt().coerceIn(0, gridY - 1)
                val ty1 = min(gridY - 1, ty0 + 1)
                val wy = fy - ty0

                val row = y * width
                for (x in 0 until width) {
                    val fx = ((x + 0.5f) / tileW - 0.5f).coerceIn(0f, (gridX - 1).toFloat())
                    val tx0 = fx.toInt().coerceIn(0, gridX - 1)
                    val tx1 = min(gridX - 1, tx0 + 1)
                    val wx = fx - tx0

                    val idx = row + x
                    val origL = lArray[idx]
                    val bin = (origL * 2.55f).roundToInt().coerceIn(0, 255)

                    val c00 = cdfs[ty0][tx0][bin]
                    val c10 = cdfs[ty0][tx1][bin]
                    val c01 = cdfs[ty1][tx0][bin]
                    val c11 = cdfs[ty1][tx1][bin]

                    val top = c00 + (c10 - c00) * wx
                    val bottom = c01 + (c11 - c01) * wx
                    val mappedL = top + (bottom - top) * wy
                    // Blend gently with original L* to preserve tonal smoothness.
                    val newL = (origL * 0.35f + mappedL * 0.65f).coerceIn(0f, 100f)

                    val alpha = (argb[idx] ushr 24) and 0xFF
                    argb[idx] = PurePixelMetrics.labToArgb(newL, aArray[idx], bArray[idx], alpha)
                }
            }
        }
    }
}

/**
 * Native-resolution (up to 16 MP) parallel stripe image processor executing curve upsampling,
 * portrait selective fill, protected white balance, OpenCV/Pure LAB CLAHE, chroma denoise,
 * and thresholded micro-sharpening directly on native sensor pixels.
 */
class NativeResolutionProcessor {

    private val openCvAttempted = AtomicBoolean(false)
    private val openCvAvailable = AtomicBoolean(false)

    suspend fun applyZeroDceCurveMaps(
        argb: IntArray,
        width: Int,
        height: Int,
        curveMaps: CurveParameterMaps,
    ) {
        val mapW = curveMaps.width
        val mapH = curveMaps.height
        val maps = curveMaps.maps
        if (mapW <= 0 || mapH <= 0 || maps.size < 8) return

        val scaleX = if (width > 1) (mapW - 1).toFloat() / (width - 1).toFloat() else 0f
        val scaleY = if (height > 1) (mapH - 1).toFloat() / (height - 1).toFloat() else 0f

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val fy = (y * scaleY).coerceIn(0f, (mapH - 1).toFloat())
                val y0 = fy.toInt()
                val y1 = min(mapH - 1, y0 + 1)
                val wy = fy - y0
                val rowMap0 = y0 * mapW
                val rowMap1 = y1 * mapW
                val rowImg = y * width

                for (x in 0 until width) {
                    val fx = (x * scaleX).coerceIn(0f, (mapW - 1).toFloat())
                    val x0 = fx.toInt()
                    val x1 = min(mapW - 1, x0 + 1)
                    val wx = fx - x0

                    val i00 = rowMap0 + x0
                    val i10 = rowMap0 + x1
                    val i01 = rowMap1 + x0
                    val i11 = rowMap1 + x1

                    val idx = rowImg + x
                    val px = argb[idx]
                    val a = px ushr 24
                    var r = ((px ushr 16) and 0xFF) / 255f
                    var g = ((px ushr 8) and 0xFF) / 255f
                    var b = (px and 0xFF) / 255f

                    for (k in 0 until 8) {
                        val map = maps[k]
                        val top = map[i00] + (map[i10] - map[i00]) * wx
                        val bottom = map[i01] + (map[i11] - map[i01]) * wx
                        val aK = top + (bottom - top) * wy
                        r = (r + aK * r * (1f - r)).coerceIn(0f, 1f)
                        g = (g + aK * g * (1f - g)).coerceIn(0f, 1f)
                        b = (b + aK * b * (1f - b)).coerceIn(0f, 1f)
                    }

                    val outR = (r * 255f).roundToInt().coerceIn(0, 255)
                    val outG = (g * 255f).roundToInt().coerceIn(0, 255)
                    val outB = (b * 255f).roundToInt().coerceIn(0, 255)
                    argb[idx] = (a shl 24) or (outR shl 16) or (outG shl 8) or outB
                }
            }
        }
    }

    suspend fun applyPortraitSelectiveFill(
        argb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
        strength: Float,
    ) {
        if (faces.isEmpty() || strength <= 0f) return
        val clampedStrength = strength.coerceIn(0f, 1f)

        val ellipses = faces.map { face ->
            val b = face.boundsNormalized
            val cx = b.centerX * width
            val cy = b.centerY * height
            val rx = max(8f, b.width * width * 0.68f)
            val ry = max(8f, b.height * height * 0.72f)
            floatArrayOf(cx, cy, rx, ry)
        }

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val row = y * width
                for (x in 0 until width) {
                    var mask = 0f
                    for (e in ellipses) {
                        val dx = (x - e[0]) / e[2]
                        val dy = (y - e[1]) / e[3]
                        val dist = hypot(dx, dy)
                        if (dist < 1f) {
                            val m = featheredMask(dist)
                            if (m > mask) mask = m
                        }
                    }
                    if (mask > 0.001f) {
                        val idx = row + x
                        val px = argb[idx]
                        val alpha = px ushr 24
                        val r = ((px ushr 16) and 0xFF) / 255f
                        val g = ((px ushr 8) and 0xFF) / 255f
                        val b = (px and 0xFF) / 255f

                        val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                        val shadowWeight = (1f - luma).pow(0.75f)
                        val lift = mask * clampedStrength * 0.72f * shadowWeight
                        val newR = (r + lift * r * (1f - r) + lift * 0.25f * (1f - luma)).coerceIn(0f, 1f)
                        val newG = (g + lift * g * (1f - g) + lift * 0.25f * (1f - luma)).coerceIn(0f, 1f)
                        val newB = (b + lift * b * (1f - b) + lift * 0.25f * (1f - luma)).coerceIn(0f, 1f)

                        val outR = (newR * 255f).roundToInt().coerceIn(0, 255)
                        val outG = (newG * 255f).roundToInt().coerceIn(0, 255)
                        val outB = (newB * 255f).roundToInt().coerceIn(0, 255)
                        argb[idx] = (alpha shl 24) or (outR shl 16) or (outG shl 8) or outB
                    }
                }
            }
        }
    }

    suspend fun applyWhiteBalanceNeutralization(
        argb: IntArray,
        width: Int,
        height: Int,
        labMeanA: Float,
        labMeanB: Float,
        faces: List<FaceRegion>,
        strength: Float,
    ) {
        if (strength <= 0f) return
        val aShift = -labMeanA * strength.coerceIn(0f, 1f) * 0.65f
        val bShift = -labMeanB * strength.coerceIn(0f, 1f) * 0.65f
        if (abs(aShift) < 0.5f && abs(bShift) < 0.5f) return

        val faceBoxes = faces.map { f ->
            floatArrayOf(
                f.boundsNormalized.left * width,
                f.boundsNormalized.top * height,
                f.boundsNormalized.right * width,
                f.boundsNormalized.bottom * height,
            )
        }

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val row = y * width
                for (x in 0 until width) {
                    val idx = row + x
                    val px = argb[idx]
                    val alpha = (px ushr 24) and 0xFF
                    val lab = PurePixelMetrics.rgbToLab(
                        (px ushr 16) and 0xFF,
                        (px ushr 8) and 0xFF,
                        px and 0xFF,
                    )

                    val inFaceBox = faceBoxes.any { box ->
                        x >= box[0] && x <= box[2] && y >= box[1] && y <= box[3]
                    }
                    val inSkinCorridor = lab.l in 20f..86f && lab.a in 3f..28f && lab.b in 5f..35f
                    val protectionFactor = when {
                        inFaceBox && inSkinCorridor -> 0.30f
                        inFaceBox || inSkinCorridor -> 0.48f
                        else -> 1.0f
                    }

                    // Roll off near black/white neutrals to prevent tinted shadows or highlights.
                    val midtoneWeight = (1f - abs(lab.l - 50f) / 60f).coerceIn(0.25f, 1f)
                    val newA = (lab.a + aShift * protectionFactor * midtoneWeight).coerceIn(-127f, 127f)
                    val newB = (lab.b + bShift * protectionFactor * midtoneWeight).coerceIn(-127f, 127f)
                    argb[idx] = PurePixelMetrics.labToArgb(lab.l, newA, newB, alpha)
                }
            }
        }
    }

    suspend fun applyLabClahe(
        workingBitmap: Bitmap,
        argb: IntArray,
        width: Int,
        height: Int,
        strength: Float,
    ) {
        val clipLimit = (1.2f + strength.coerceIn(0f, 1f) * 0.8f).coerceIn(1.2f, 2.0f)
        val openCvApplied = tryApplyOpenCvLabClahe(workingBitmap, argb, width, height, clipLimit)
        if (!openCvApplied) {
            PureLabClahe.applyInPlace(argb, width, height, clipLimit)
        }
    }

    suspend fun applyShadowChromaDenoise(
        argb: IntArray,
        width: Int,
        height: Int,
        strength: Float,
    ) {
        if (width < 5 || height < 5 || strength <= 0f) return
        val total = width * height
        val lArr = FloatArray(total)
        val aArr = FloatArray(total)
        val bArr = FloatArray(total)

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val row = y * width
                for (x in 0 until width) {
                    val idx = row + x
                    val px = argb[idx]
                    val lab = PurePixelMetrics.rgbToLab(
                        (px ushr 16) and 0xFF,
                        (px ushr 8) and 0xFF,
                        px and 0xFF,
                    )
                    lArr[idx] = lab.l
                    aArr[idx] = lab.a
                    bArr[idx] = lab.b
                }
            }
        }

        val blend = strength.coerceIn(0f, 1f) * 0.80f
        parallelStripes(height) { startY, endY ->
            val yMin = max(1, startY)
            val yMax = min(height - 1, endY)
            for (y in yMin until yMax) {
                val row = y * width
                for (x in 1 until width - 1) {
                    val idx = row + x
                    val centerL = lArr[idx]
                    if (centerL >= 46f) continue

                    val shadowWeight = ((46f - centerL) / 46f).coerceIn(0f, 1f) * blend
                    var sumA = 0f
                    var sumB = 0f
                    var wSum = 0f

                    for (dy in -1..1) {
                        val nRow = (y + dy) * width
                        for (dx in -1..1) {
                            val nIdx = nRow + (x + dx)
                            val lDiff = abs(lArr[nIdx] - centerL)
                            val edgeW = if (lDiff < 10f) 1f - (lDiff / 10f) else 0.05f
                            sumA += aArr[nIdx] * edgeW
                            sumB += bArr[nIdx] * edgeW
                            wSum += edgeW
                        }
                    }

                    if (wSum > 0f) {
                        val avgA = sumA / wSum
                        val avgB = sumB / wSum
                        val outA = aArr[idx] + (avgA - aArr[idx]) * shadowWeight
                        val outB = bArr[idx] + (avgB - bArr[idx]) * shadowWeight
                        val alpha = (argb[idx] ushr 24) and 0xFF
                        argb[idx] = PurePixelMetrics.labToArgb(centerL, outA, outB, alpha)
                    }
                }
            }
        }
    }

    suspend fun applyOpticalMicroSharpen(
        argb: IntArray,
        width: Int,
        height: Int,
        strength: Float,
    ) {
        if (width < 3 || height < 3 || strength <= 0f) return
        val total = width * height
        val luma = FloatArray(total)
        for (i in 0 until total) {
            luma[i] = PurePixelMetrics.rec709Luminance(argb[i])
        }

        val amount = 0.25f + strength.coerceIn(0f, 1f) * 0.45f
        val coringThreshold = 0.012f
        val output = argb.copyOf()

        parallelStripes(height) { startY, endY ->
            val yMin = max(1, startY)
            val yMax = min(height - 1, endY)
            for (y in yMin until yMax) {
                val row = y * width
                val prevRow = row - width
                val nextRow = row + width
                for (x in 1 until width - 1) {
                    val idx = row + x
                    val blur = (
                        luma[prevRow + x - 1] + 2f * luma[prevRow + x] + luma[prevRow + x + 1] +
                            2f * luma[row + x - 1] + 4f * luma[idx] + 2f * luma[row + x + 1] +
                            luma[nextRow + x - 1] + 2f * luma[nextRow + x] + luma[nextRow + x + 1]
                        ) / 16f
                    val detail = luma[idx] - blur
                    if (abs(detail) <= coringThreshold) continue

                    val delta255 = (detail * amount * 255f).coerceIn(-24f, 24f)
                    val px = argb[idx]
                    val a = px ushr 24
                    val r = (((px ushr 16) and 0xFF) + delta255).roundToInt().coerceIn(0, 255)
                    val g = (((px ushr 8) and 0xFF) + delta255).roundToInt().coerceIn(0, 255)
                    val b = ((px and 0xFF) + delta255).roundToInt().coerceIn(0, 255)
                    output[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        output.copyInto(argb)
    }

    private fun tryApplyOpenCvLabClahe(
        workingBitmap: Bitmap,
        argb: IntArray,
        width: Int,
        height: Int,
        clipLimit: Float,
    ): Boolean {
        if (!ensureOpenCvLoaded()) return false
        return runCatching {
            workingBitmap.setPixels(argb, 0, width, 0, 0, width, height)
            val rgbaMat = Mat()
            val rgbMat = Mat()
            val labMat = Mat()
            val channels = ArrayList<Mat>(3)
            try {
                Utils.bitmapToMat(workingBitmap, rgbaMat)
                Imgproc.cvtColor(rgbaMat, rgbMat, Imgproc.COLOR_RGBA2RGB)
                Imgproc.cvtColor(rgbMat, labMat, Imgproc.COLOR_RGB2Lab)
                Core.split(labMat, channels)
                if (channels.size >= 3) {
                    val clahe = Imgproc.createCLAHE(clipLimit.toDouble(), Size(8.0, 8.0))
                    clahe.apply(channels[0], channels[0])
                    Core.merge(channels, labMat)
                    Imgproc.cvtColor(labMat, rgbMat, Imgproc.COLOR_Lab2RGB)
                    Imgproc.cvtColor(rgbMat, rgbaMat, Imgproc.COLOR_RGB2RGBA)
                    Utils.matToBitmap(rgbaMat, workingBitmap)
                    workingBitmap.getPixels(argb, 0, width, 0, 0, width, height)
                    true
                } else {
                    false
                }
            } finally {
                channels.forEach { it.release() }
                labMat.release()
                rgbMat.release()
                rgbaMat.release()
            }
        }.getOrDefault(false)
    }

    private fun ensureOpenCvLoaded(): Boolean {
        if (!openCvAttempted.get()) {
            val loaded = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
            openCvAvailable.set(loaded)
            openCvAttempted.set(true)
        }
        return openCvAvailable.get()
    }

    private fun featheredMask(normalizedDistance: Float): Float {
        if (normalizedDistance <= 0.42f) return 1f
        if (normalizedDistance >= 1f) return 0f
        val t = ((normalizedDistance - 0.42f) / 0.58f).coerceIn(0f, 1f)
        // Smoothstep falloff: 1 - (3t^2 - 2t^3)
        return (1f - t * t * (3f - 2f * t)).coerceIn(0f, 1f)
    }
}

private suspend fun parallelStripes(
    height: Int,
    block: (startY: Int, endY: Int) -> Unit,
) {
    if (height <= 64) {
        block(0, height)
        return
    }
    val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    val stripeHeight = max(32, (height + workers - 1) / workers)
    coroutineScope {
        val jobs = (0 until height step stripeHeight).map { startY ->
            val endY = min(height, startY + stripeHeight)
            async(Dispatchers.Default) {
                block(startY, endY)
            }
        }
        jobs.awaitAll()
    }
}
