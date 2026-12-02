package com.nous.camera.engine.router

import android.graphics.Bitmap
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.SubjectMask
import com.nous.camera.engine.analyzer.PurePixelMetrics
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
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
        if (width <= 0 || height <= 0 || argb.size < width * height) return

        val enhRgb = curveMaps.enhancedRgb512
        val inpRgb = curveMaps.inputRgb512
        if (enhRgb != null && inpRgb != null && enhRgb.size >= 3 && enhRgb.size == inpRgb.size) {
            val (pW, pH) = resolveProxyDimensions(
                hintWidth = curveMaps.width,
                hintHeight = curveMaps.height,
                rgbFloatCount = enhRgb.size,
            )
            if (pW > 0 && pH > 0 && enhRgb.size >= pW * pH * 3) {
                applyGuidedRgbGainUpsampling(
                    argb = argb,
                    width = width,
                    height = height,
                    proxyW = pW,
                    proxyH = pH,
                    enhancedRgb = enhRgb,
                    inputRgb = inpRgb,
                )
                return
            }
        }

        val mapW = curveMaps.width
        val mapH = curveMaps.height
        val maps = curveMaps.maps
        val mapSize = mapW * mapH
        if (mapW <= 0 || mapH <= 0 || maps.size < 8 || maps.any { it.size < mapSize }) return

        val proxyLuma = if (inpRgb != null && inpRgb.size >= mapSize * 3) {
            FloatArray(mapSize) { i ->
                val base = i * 3
                val r = inpRgb[base].coerceIn(0f, 1f)
                val g = inpRgb[base + 1].coerceIn(0f, 1f)
                val b = inpRgb[base + 2].coerceIn(0f, 1f)
                (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
            }
        } else {
            downsampleNativeLuma(argb, width, height, mapW, mapH)
        }

        val scaleX = if (width > 1) (mapW - 1).toFloat() / (width - 1).toFloat() else 0f
        val scaleY = if (height > 1) (mapH - 1).toFloat() / (height - 1).toFloat() else 0f

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val fy = (y * scaleY).coerceIn(0f, (mapH - 1).toFloat())
                val y0 = fy.toInt()
                val y1 = min(mapH - 1, y0 + 1)
                val wy = fy - y0
                val oneMinusWy = 1f - wy
                val rowMap0 = y0 * mapW
                val rowMap1 = y1 * mapW
                val rowImg = y * width

                for (x in 0 until width) {
                    val fx = (x * scaleX).coerceIn(0f, (mapW - 1).toFloat())
                    val x0 = fx.toInt()
                    val x1 = min(mapW - 1, x0 + 1)
                    val wx = fx - x0
                    val oneMinusWx = 1f - wx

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
                    val nativeLuma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)

                    val w00 = (oneMinusWx * oneMinusWy) / (1f + abs(nativeLuma - proxyLuma[i00]) * 18f)
                    val w10 = (wx * oneMinusWy) / (1f + abs(nativeLuma - proxyLuma[i10]) * 18f)
                    val w01 = (oneMinusWx * wy) / (1f + abs(nativeLuma - proxyLuma[i01]) * 18f)
                    val w11 = (wx * wy) / (1f + abs(nativeLuma - proxyLuma[i11]) * 18f)
                    val wSum = w00 + w10 + w01 + w11
                    val invW = if (wSum > 1e-6f) 1f / wSum else 0f

                    for (k in 0 until 8) {
                        val map = maps[k]
                        val aK = if (invW > 0f) {
                            (w00 * map[i00] + w10 * map[i10] + w01 * map[i01] + w11 * map[i11]) * invW
                        } else {
                            val top = map[i00] + (map[i10] - map[i00]) * wx
                            val bottom = map[i01] + (map[i11] - map[i01]) * wx
                            top + (bottom - top) * wy
                        }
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

    private suspend fun applyGuidedRgbGainUpsampling(
        argb: IntArray,
        width: Int,
        height: Int,
        proxyW: Int,
        proxyH: Int,
        enhancedRgb: FloatArray,
        inputRgb: FloatArray,
    ) {
        val totalProxy = proxyW * proxyH
        val gainR = FloatArray(totalProxy)
        val gainG = FloatArray(totalProxy)
        val gainB = FloatArray(totalProxy)
        val proxyLuma = FloatArray(totalProxy)

        for (i in 0 until totalProxy) {
            val base = i * 3
            val inR = inputRgb[base].coerceIn(0f, 1f)
            val inG = inputRgb[base + 1].coerceIn(0f, 1f)
            val inB = inputRgb[base + 2].coerceIn(0f, 1f)

            val enhR = enhancedRgb[base].coerceIn(0f, 1f)
            val enhG = enhancedRgb[base + 1].coerceIn(0f, 1f)
            val enhB = enhancedRgb[base + 2].coerceIn(0f, 1f)

            gainR[i] = (enhR / max(inR, 0.015f)).coerceIn(0.45f, 3.8f)
            gainG[i] = (enhG / max(inG, 0.015f)).coerceIn(0.45f, 3.8f)
            gainB[i] = (enhB / max(inB, 0.015f)).coerceIn(0.45f, 3.8f)
            proxyLuma[i] = (0.2126f * inR + 0.7152f * inG + 0.0722f * inB).coerceIn(0f, 1f)
        }

        val scaleX = if (width > 1) (proxyW - 1).toFloat() / (width - 1).toFloat() else 0f
        val scaleY = if (height > 1) (proxyH - 1).toFloat() / (height - 1).toFloat() else 0f

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val fy = (y * scaleY).coerceIn(0f, (proxyH - 1).toFloat())
                val y0 = fy.toInt()
                val y1 = min(proxyH - 1, y0 + 1)
                val wy = fy - y0
                val oneMinusWy = 1f - wy
                val rowMap0 = y0 * proxyW
                val rowMap1 = y1 * proxyW
                val rowImg = y * width

                for (x in 0 until width) {
                    val fx = (x * scaleX).coerceIn(0f, (proxyW - 1).toFloat())
                    val x0 = fx.toInt()
                    val x1 = min(proxyW - 1, x0 + 1)
                    val wx = fx - x0
                    val oneMinusWx = 1f - wx

                    val i00 = rowMap0 + x0
                    val i10 = rowMap0 + x1
                    val i01 = rowMap1 + x0
                    val i11 = rowMap1 + x1

                    val idx = rowImg + x
                    val px = argb[idx]
                    val a = px ushr 24
                    val r = ((px ushr 16) and 0xFF) / 255f
                    val g = ((px ushr 8) and 0xFF) / 255f
                    val b = (px and 0xFF) / 255f
                    val nativeLuma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)

                    val w00 = (oneMinusWx * oneMinusWy) / (1f + abs(nativeLuma - proxyLuma[i00]) * 18f)
                    val w10 = (wx * oneMinusWy) / (1f + abs(nativeLuma - proxyLuma[i10]) * 18f)
                    val w01 = (oneMinusWx * wy) / (1f + abs(nativeLuma - proxyLuma[i01]) * 18f)
                    val w11 = (wx * wy) / (1f + abs(nativeLuma - proxyLuma[i11]) * 18f)
                    val wSum = w00 + w10 + w01 + w11

                    val (gR, gG, gB) = if (wSum > 1e-6f) {
                        val invW = 1f / wSum
                        Triple(
                            (w00 * gainR[i00] + w10 * gainR[i10] + w01 * gainR[i01] + w11 * gainR[i11]) * invW,
                            (w00 * gainG[i00] + w10 * gainG[i10] + w01 * gainG[i01] + w11 * gainG[i11]) * invW,
                            (w00 * gainB[i00] + w10 * gainB[i10] + w01 * gainB[i01] + w11 * gainB[i11]) * invW,
                        )
                    } else {
                        Triple(gainR[i00], gainG[i00], gainB[i00])
                    }

                    val outR = (applyGainWithHighlightShoulder(r, gR) * 255f).roundToInt().coerceIn(0, 255)
                    val outG = (applyGainWithHighlightShoulder(g, gG) * 255f).roundToInt().coerceIn(0, 255)
                    val outB = (applyGainWithHighlightShoulder(b, gB) * 255f).roundToInt().coerceIn(0, 255)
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
        subjectMask: SubjectMask? = null,
    ) {
        if (width <= 0 || height <= 0 || argb.size < width * height || strength <= 0f) return
        val useSubjectMask = subjectMask != null &&
            subjectMask.width > 0 &&
            subjectMask.height > 0 &&
            subjectMask.coverageRatio >= 0.03f &&
            subjectMask.alpha.size == subjectMask.width * subjectMask.height
        if (faces.isEmpty() && !useSubjectMask) return

        val clampedStrength = strength.coerceIn(0f, 1f)

        val ellipses = faces.map { face ->
            val b = face.boundsNormalized
            val cx = b.centerX * width
            val cy = b.centerY * height
            val rx = max(8f, b.width * width * 0.68f)
            val ry = max(8f, b.height * height * 0.72f)
            floatArrayOf(cx, cy, rx, ry)
        }

        val maskW = subjectMask?.width ?: 0
        val maskH = subjectMask?.height ?: 0
        val maskAlphaArr = subjectMask?.alpha
        val maskScaleX = if (useSubjectMask && width > 1) (maskW - 1).toFloat() / (width - 1).toFloat() else 0f
        val maskScaleY = if (useSubjectMask && height > 1) (maskH - 1).toFloat() / (height - 1).toFloat() else 0f

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val row = y * width
                var mY0 = 0
                var mY1 = 0
                var mWy = 0f
                if (useSubjectMask) {
                    val fy = (y * maskScaleY).coerceIn(0f, (maskH - 1).toFloat())
                    mY0 = fy.toInt()
                    mY1 = min(maskH - 1, mY0 + 1)
                    mWy = fy - mY0
                }
                val mRow0 = mY0 * maskW
                val mRow1 = mY1 * maskW

                for (x in 0 until width) {
                    var faceEllipseAlpha = 0f
                    for (e in ellipses) {
                        val dx = (x - e[0]) / e[2]
                        val dy = (y - e[1]) / e[3]
                        val dist = hypot(dx, dy)
                        if (dist < 1f) {
                            val m = featheredMask(dist)
                            if (m > faceEllipseAlpha) faceEllipseAlpha = m
                        }
                    }

                    val subjectAlpha = if (useSubjectMask && maskAlphaArr != null) {
                        val fx = (x * maskScaleX).coerceIn(0f, (maskW - 1).toFloat())
                        val mX0 = fx.toInt()
                        val mX1 = min(maskW - 1, mX0 + 1)
                        val mWx = fx - mX0
                        val a00 = maskAlphaArr[mRow0 + mX0]
                        val a10 = maskAlphaArr[mRow0 + mX1]
                        val a01 = maskAlphaArr[mRow1 + mX0]
                        val a11 = maskAlphaArr[mRow1 + mX1]
                        val top = a00 + (a10 - a00) * mWx
                        val bottom = a01 + (a11 - a01) * mWx
                        (top + (bottom - top) * mWy).coerceIn(0f, 1f)
                    } else {
                        0f
                    }

                    val mask = max(subjectAlpha, faceEllipseAlpha)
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

    suspend fun applyTonalSCurveAndPresence(
        argb: IntArray,
        width: Int,
        height: Int,
        strength: Float,
        subjectMask: SubjectMask? = null,
    ) {
        if (width <= 0 || height <= 0 || argb.size < width * height || strength <= 0f) return
        val clampedStrength = strength.coerceIn(0f, 1f)
        val k = 0.55f * clampedStrength

        val useSubjectPresence = subjectMask != null &&
            subjectMask.width > 0 &&
            subjectMask.height > 0 &&
            subjectMask.coverageRatio in 0.04f..0.75f &&
            subjectMask.alpha.size == subjectMask.width * subjectMask.height
        val maskW = subjectMask?.width ?: 0
        val maskH = subjectMask?.height ?: 0
        val maskAlphaArr = subjectMask?.alpha
        val maskScaleX = if (useSubjectPresence && width > 1) (maskW - 1).toFloat() / (width - 1).toFloat() else 0f
        val maskScaleY = if (useSubjectPresence && height > 1) (maskH - 1).toFloat() / (height - 1).toFloat() else 0f

        parallelStripes(height) { startY, endY ->
            for (y in startY until endY) {
                val row = y * width
                var mY0 = 0
                var mY1 = 0
                var mWy = 0f
                if (useSubjectPresence) {
                    val fy = (y * maskScaleY).coerceIn(0f, (maskH - 1).toFloat())
                    mY0 = fy.toInt()
                    mY1 = min(maskH - 1, mY0 + 1)
                    mWy = fy - mY0
                }
                val mRow0 = mY0 * maskW
                val mRow1 = mY1 * maskW

                for (x in 0 until width) {
                    val idx = row + x
                    val px = argb[idx]
                    val alpha = px ushr 24
                    val r = ((px ushr 16) and 0xFF) / 255f
                    val g = ((px ushr 8) and 0xFF) / 255f
                    val b = (px and 0xFF) / 255f

                    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                    if (luma <= 1e-4f) continue

                    // Subtle black anchor near shadows + smooth S-curve around pivot 0.46 + shoulder above 0.80.
                    val curveDelta = k * luma * (1f - luma) * (luma - 0.46f)
                    var targetY = if (luma > 0.80f) {
                        val liftFade = ((0.96f - luma) / 0.16f).coerceIn(0f, 1f)
                        val shoulderRoll = (luma - 0.80f) * 0.10f * clampedStrength * ((1f - luma) / 0.20f)
                        (luma + curveDelta * liftFade - shoulderRoll).coerceIn(0f, 1f)
                    } else {
                        (luma + curveDelta).coerceIn(0f, 1f)
                    }

                    if (useSubjectPresence && maskAlphaArr != null) {
                        val fx = (x * maskScaleX).coerceIn(0f, (maskW - 1).toFloat())
                        val mX0 = fx.toInt()
                        val mX1 = min(maskW - 1, mX0 + 1)
                        val mWx = fx - mX0
                        val a00 = maskAlphaArr[mRow0 + mX0]
                        val a10 = maskAlphaArr[mRow0 + mX1]
                        val a01 = maskAlphaArr[mRow1 + mX0]
                        val a11 = maskAlphaArr[mRow1 + mX1]
                        val top = a00 + (a10 - a00) * mWx
                        val bottom = a01 + (a11 - a01) * mWx
                        val subjAlpha = (top + (bottom - top) * mWy).coerceIn(0f, 1f)
                        val presenceMod = (subjAlpha * 0.04f - (1f - subjAlpha) * 0.015f) *
                            clampedStrength * (4f * targetY * (1f - targetY))
                        targetY = (targetY + presenceMod).coerceIn(0f, 1f)
                    }

                    val scale = (targetY / max(luma, 1e-4f)).coerceIn(0f, 2.5f)
                    var outR = r * scale
                    var outG = g * scale
                    var outB = b * scale

                    // Soft highlight desaturation safety to avoid single-channel hue clipping.
                    val maxChannel = max(outR, max(outG, outB))
                    if (maxChannel > 0.92f) {
                        val desatT = ((maxChannel - 0.92f) / 0.25f).coerceIn(0f, 0.45f)
                        outR += (targetY - outR) * desatT
                        outG += (targetY - outG) * desatT
                        outB += (targetY - outB) * desatT
                    }

                    val byteR = (outR * 255f).roundToInt().coerceIn(0, 255)
                    val byteG = (outG * 255f).roundToInt().coerceIn(0, 255)
                    val byteB = (outB * 255f).roundToInt().coerceIn(0, 255)
                    argb[idx] = (alpha shl 24) or (byteR shl 16) or (byteG shl 8) or byteB
                }
            }
        }
    }

    suspend fun applySelectiveColorVibrance(
        argb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
        strength: Float,
    ) {
        if (width <= 0 || height <= 0 || argb.size < width * height || strength <= 0f) return
        val clampedStrength = strength.coerceIn(0f, 1f)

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

                    val chroma = hypot(lab.a, lab.b)
                    if (chroma < 0.8f) continue

                    val mutedFactor = 1f - (chroma / 55f).coerceIn(0f, 1f)
                    if (mutedFactor <= 0.001f) continue

                    val lumaGuard = ((lab.l - 5f) / 15f).coerceIn(0.15f, 1f) *
                        ((100f - lab.l) / 12f).coerceIn(0.25f, 1f)

                    val inFaceBox = faceBoxes.any { box ->
                        x >= box[0] && x <= box[2] && y >= box[1] && y <= box[3]
                    }
                    val inSkinCorridor = lab.l in 20f..88f && lab.a in 2f..30f && lab.b in 4f..36f
                    val protection = when {
                        inFaceBox && inSkinCorridor -> 0.15f
                        inSkinCorridor -> 0.28f
                        inFaceBox -> 0.30f
                        else -> 1.0f
                    }

                    val boost = 1f + clampedStrength * 0.42f * mutedFactor * lumaGuard * protection
                    val newA = (lab.a * boost).coerceIn(-127f, 127f)
                    val newB = (lab.b * boost).coerceIn(-127f, 127f)
                    argb[idx] = PurePixelMetrics.labToArgb(lab.l, newA, newB, alpha)
                }
            }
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
        vdsrResidual256: FloatArray? = null,
    ) {
        if (width < 3 || height < 3 || strength <= 0f) return
        val total = width * height
        val luma = FloatArray(total)
        for (i in 0 until total) {
            luma[i] = PurePixelMetrics.rec709Luminance(argb[i])
        }

        val hasVdsr = vdsrResidual256 != null && vdsrResidual256.size == 256 * 256
        val vdsrScaleX = if (width > 1) 255f / (width - 1).toFloat() else 0f
        val vdsrScaleY = if (height > 1) 255f / (height - 1).toFloat() else 0f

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

                var vY0 = 0
                var vY1 = 0
                var vWy = 0f
                if (hasVdsr) {
                    val fy = (y * vdsrScaleY).coerceIn(0f, 255f)
                    vY0 = fy.toInt()
                    vY1 = min(255, vY0 + 1)
                    vWy = fy - vY0
                }
                val vRow0 = vY0 * 256
                val vRow1 = vY1 * 256

                for (x in 1 until width - 1) {
                    val idx = row + x
                    val blur = (
                        luma[prevRow + x - 1] + 2f * luma[prevRow + x] + luma[prevRow + x + 1] +
                            2f * luma[row + x - 1] + 4f * luma[idx] + 2f * luma[row + x + 1] +
                            luma[nextRow + x - 1] + 2f * luma[nextRow + x] + luma[nextRow + x + 1]
                        ) / 16f
                    val laplacianDetail = luma[idx] - blur
                    val detail = if (hasVdsr && vdsrResidual256 != null) {
                        val fx = (x * vdsrScaleX).coerceIn(0f, 255f)
                        val x0 = fx.toInt()
                        val x1 = min(255, x0 + 1)
                        val wx = fx - x0
                        val r00 = vdsrResidual256[vRow0 + x0]
                        val r10 = vdsrResidual256[vRow0 + x1]
                        val r01 = vdsrResidual256[vRow1 + x0]
                        val r11 = vdsrResidual256[vRow1 + x1]
                        val top = r00 + (r10 - r00) * wx
                        val bottom = r01 + (r11 - r01) * wx
                        val deltaVdsr = top + (bottom - top) * vWy
                        0.65f * laplacianDetail + 0.85f * deltaVdsr
                    } else {
                        laplacianDetail
                    }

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

    private fun applyGainWithHighlightShoulder(channel: Float, gain: Float): Float {
        val raw = channel * gain
        if (raw <= 0.85f) return raw.coerceIn(0f, 1f)
        val ceiling = max(channel, 0.85f)
        if (raw <= ceiling) return raw.coerceIn(0f, 1f)
        val excess = raw - ceiling
        val headroom = (1f - ceiling).coerceAtLeast(0.01f)
        return (ceiling + headroom * (excess / (excess + headroom))).coerceIn(0f, 1f)
    }

    private fun resolveProxyDimensions(
        hintWidth: Int,
        hintHeight: Int,
        rgbFloatCount: Int,
    ): Pair<Int, Int> {
        if (hintWidth > 0 && hintHeight > 0 && hintWidth * hintHeight * 3 == rgbFloatCount) {
            return hintWidth to hintHeight
        }
        val side = sqrt((rgbFloatCount / 3).toDouble()).roundToInt()
        if (side > 0 && side * side * 3 == rgbFloatCount) {
            return side to side
        }
        return hintWidth to hintHeight
    }

    private fun downsampleNativeLuma(
        argb: IntArray,
        width: Int,
        height: Int,
        proxyW: Int,
        proxyH: Int,
    ): FloatArray {
        val out = FloatArray(proxyW * proxyH)
        val scaleX = if (proxyW > 1) (width - 1).toFloat() / (proxyW - 1).toFloat() else 0f
        val scaleY = if (proxyH > 1) (height - 1).toFloat() / (proxyH - 1).toFloat() else 0f
        for (py in 0 until proxyH) {
            val ny = (py * scaleY).roundToInt().coerceIn(0, height - 1)
            val row = ny * width
            val dstRow = py * proxyW
            for (px in 0 until proxyW) {
                val nx = (px * scaleX).roundToInt().coerceIn(0, width - 1)
                out[dstRow + px] = PurePixelMetrics.rec709Luminance(argb[row + nx])
            }
        }
        return out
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
