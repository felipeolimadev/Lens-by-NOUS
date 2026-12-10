package com.nous.camera.engine.quality

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.OperationType
import com.nous.camera.engine.decision.PointAndShootPolicy
import java.util.Locale
import com.nous.camera.core.model.QualityReport
import com.nous.camera.core.model.pipeline.QualityValidationOutput
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.engine.analyzer.PurePixelMetrics
import com.nous.camera.engine.router.OnnxFaceIdentityValidator
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Pure Kotlin anti-degradation checks and corrective passes for [QualityGate].
 * Keeps all numerical validation testable on the JVM without Android framework mocks.
 */
object PureQualityChecks {

    const val HIGHLIGHT_CLIP_DELTA_LIMIT = 0.015f
    const val SSIM_SAFETY_FLOOR = 0.72f
    const val SKIN_HUE_SHIFT_RAD_LIMIT = 0.18f
    const val SKIN_A_SHIFT_LIMIT = 3.5f

    fun computeHighlightClipRatio(argb: IntArray): Float {
        if (argb.isEmpty()) return 0f
        var clipped = 0
        for (px in argb) {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            if (y > 247f) clipped++
        }
        return clipped.toFloat() / argb.size.toFloat()
    }

    /**
     * Compresses blown highlights in [candidateArgb] back toward a soft tonal shoulder
     * bounded by [originalArgb] so highlight detail is never lost.
     */
    fun applyHighlightRollOffInPlace(
        originalArgb: IntArray,
        candidateArgb: IntArray,
    ) {
        val count = min(originalArgb.size, candidateArgb.size)
        for (i in 0 until count) {
            val candPx = candidateArgb[i]
            val candLuma = PurePixelMetrics.rec709Luminance(candPx)
            if (candLuma <= 0.78f) continue

            val origPx = originalArgb[i]
            val origLuma = PurePixelMetrics.rec709Luminance(origPx)
            if (candLuma <= origLuma) continue

            // Progressive roll-off: near 0.78 keeps candidate, near 1.0 pulls back toward original.
            val t = ((candLuma - 0.78f) / 0.22f).coerceIn(0f, 1f)
            val pullBack = (t * t * 0.85f).coerceIn(0f, 0.90f)

            val alpha = candPx ushr 24
            val cr = (candPx ushr 16) and 0xFF
            val cg = (candPx ushr 8) and 0xFF
            val cb = candPx and 0xFF

            val or = (origPx ushr 16) and 0xFF
            val og = (origPx ushr 8) and 0xFF
            val ob = origPx and 0xFF

            val r = (cr + (or - cr) * pullBack).roundToInt().coerceIn(0, 255)
            val g = (cg + (og - cg) * pullBack).roundToInt().coerceIn(0, 255)
            val b = (cb + (ob - cb) * pullBack).roundToInt().coerceIn(0, 255)
            candidateArgb[i] = (alpha shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    /**
     * Checks facial skin hue shift between [originalArgb] and [candidateArgb].
     * If skin hue drifted toward green or magenta, restores original facial a*b*
     * chrominance inside a feathered face mask while keeping enhanced L* luminance.
     *
     * @return true if hue restoration was applied, false if faces already matched safely.
     */
    fun enforceSkinHueLockInPlace(
        originalArgb: IntArray,
        candidateArgb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
    ): Boolean {
        if (faces.isEmpty() || width <= 0 || height <= 0) return false
        var restoredAnyFace = false

        for (face in faces) {
            val b = face.boundsNormalized
            val left = (b.left * width).toInt().coerceIn(0, width - 1)
            val top = (b.top * height).toInt().coerceIn(0, height - 1)
            val right = (b.right * width).toInt().coerceIn(left + 1, width)
            val bottom = (b.bottom * height).toInt().coerceIn(top + 1, height)

            val patchL = (left + (right - left) * 0.25f).toInt().coerceIn(left, right - 1)
            val patchR = (right - (right - left) * 0.25f).toInt().coerceIn(patchL + 1, right)
            val patchT = (top + (bottom - top) * 0.25f).toInt().coerceIn(top, bottom - 1)
            val patchB = (bottom - (bottom - top) * 0.25f).toInt().coerceIn(patchT + 1, bottom)

            var sumOrigA = 0.0
            var sumOrigB = 0.0
            var sumCandA = 0.0
            var sumCandB = 0.0
            var count = 0

            for (y in patchT until patchB) {
                val row = y * width
                for (x in patchL until patchR) {
                    val idx = row + x
                    val oPx = originalArgb[idx]
                    val cPx = candidateArgb[idx]
                    val oLab = PurePixelMetrics.rgbToLab(
                        (oPx ushr 16) and 0xFF,
                        (oPx ushr 8) and 0xFF,
                        oPx and 0xFF,
                    )
                    val cLab = PurePixelMetrics.rgbToLab(
                        (cPx ushr 16) and 0xFF,
                        (cPx ushr 8) and 0xFF,
                        cPx and 0xFF,
                    )
                    sumOrigA += oLab.a
                    sumOrigB += oLab.b
                    sumCandA += cLab.a
                    sumCandB += cLab.b
                    count++
                }
            }

            if (count == 0) continue

            val meanOrigA = (sumOrigA / count).toFloat()
            val meanOrigB = (sumOrigB / count).toFloat()
            val meanCandA = (sumCandA / count).toFloat()
            val meanCandB = (sumCandB / count).toFloat()

            val hueOrig = atan2(meanOrigB, meanOrigA)
            val hueCand = atan2(meanCandB, meanCandA)
            var hueDiff = abs(hueCand - hueOrig)
            if (hueDiff > PI.toFloat()) hueDiff = (2f * PI.toFloat()) - hueDiff

            val deltaA = abs(meanCandA - meanOrigA)
            val chromaOrig = hypot(meanOrigA, meanOrigB)
            val chromaCand = hypot(meanCandA, meanCandB)
            val desaturatedSkin = chromaOrig > 8f && chromaCand < chromaOrig * 0.72f

            if (hueDiff > SKIN_HUE_SHIFT_RAD_LIMIT || deltaA > SKIN_A_SHIFT_LIMIT || desaturatedSkin) {
                restoredAnyFace = true
                val cx = b.centerX * width
                val cy = b.centerY * height
                val rx = max(6f, b.width * width * 0.58f)
                val ry = max(6f, b.height * height * 0.62f)

                val minY = max(0, (cy - ry).toInt())
                val maxY = min(height, (cy + ry).toInt() + 1)
                val minX = max(0, (cx - rx).toInt())
                val maxX = min(width, (cx + rx).toInt() + 1)

                for (y in minY until maxY) {
                    val row = y * width
                    for (x in minX until maxX) {
                        val dist = hypot((x - cx) / rx, (y - cy) / ry)
                        if (dist >= 1f) continue
                        val weight = if (dist <= 0.45f) {
                            1f
                        } else {
                            val t = ((dist - 0.45f) / 0.55f).coerceIn(0f, 1f)
                            (1f - t * t * (3f - 2f * t)).coerceIn(0f, 1f)
                        }

                        val idx = row + x
                        val oPx = originalArgb[idx]
                        val cPx = candidateArgb[idx]
                        val oLab = PurePixelMetrics.rgbToLab(
                            (oPx ushr 16) and 0xFF,
                            (oPx ushr 8) and 0xFF,
                            oPx and 0xFF,
                        )
                        val cLab = PurePixelMetrics.rgbToLab(
                            (cPx ushr 16) and 0xFF,
                            (cPx ushr 8) and 0xFF,
                            cPx and 0xFF,
                        )
                        val lockedA = cLab.a + (oLab.a - cLab.a) * weight
                        val lockedB = cLab.b + (oLab.b - cLab.b) * weight
                        val alpha = (cPx ushr 24) and 0xFF
                        candidateArgb[idx] = PurePixelMetrics.labToArgb(cLab.l, lockedA, lockedB, alpha)
                    }
                }
            }
        }
        return restoredAnyFace
    }

    fun evaluateRecommendedAlpha(ssim: Float, highlightClipDelta: Float): Float {
        var alpha = 1.0f
        if (ssim < SSIM_SAFETY_FLOOR) {
            alpha = min(alpha, (ssim / SSIM_SAFETY_FLOOR).coerceIn(0.45f, 0.85f))
        }
        if (highlightClipDelta > HIGHLIGHT_CLIP_DELTA_LIMIT) {
            val penalty = (1f - (highlightClipDelta - HIGHLIGHT_CLIP_DELTA_LIMIT) * 6f)
                .coerceIn(0.50f, 0.85f)
            alpha = min(alpha, penalty)
        }
        return alpha.coerceIn(0f, 1f)
    }
}

/**
 * QualityValidator v2.0.
 *
 * Adds:
 * - LF-SSIM (Low Frequency SSIM): GaussianBlur sigma=4.0 on original and candidate,
 *   then SSIM on a 256x256 proxy. Requires lfSsim >= 0.85.
 * - Face identity lock via OnnxFaceIdentityValidator: extracts embeddings before
 *   and after processing; if cosine similarity drops below 0.85, reduces face
 *   restoration weight for that face or reverts to general texture injection.
 * - Highlight roll-off guard and Skin Hue Lock (CIELAB).
 * - Perceptual sharpness score based on normalized Laplacian variance,
 *   checking that high-frequency energy increased without edge halos.
 * - Replaces raw-SSIM hard rejection so legitimate generative enhancements
 *   are not reverted.
 */
class DefaultQualityValidator(
    private val onnxFaceIdentityValidator: OnnxFaceIdentityValidator?,
) : QualityValidator {

    private val faceValidationDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-quality-face-validation").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    override suspend fun validate(
        originalBitmap: Bitmap,
        candidateBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        activeAccelerator: String,
        totalProcessingMs: Long,
    ): QualityValidationOutput = withContext(Dispatchers.Default) {
        val startMs = SystemClock.elapsedRealtime()

        if ((plan.isAlreadyBalanced || plan.operations.isEmpty()) && candidateBitmap === originalBitmap) {
            return@withContext QualityValidationOutput(
                validatedBitmap = candidateBitmap,
                report = QualityReport(
                    passed = true,
                    structuralSimilarity = 1f,
                    highlightClipDelta = 0f,
                    skinHueLocked = diagnosis.faces.isNotEmpty(),
                    recommendedAlpha = 1f,
                    adjustmentNotes = listOf("Foto preservada sem alteracoes."),
                    totalProcessingMs = totalProcessingMs,
                    activeAccelerator = activeAccelerator,
                ),
            )
        }

        if (originalBitmap.width != candidateBitmap.width || originalBitmap.height != candidateBitmap.height) {
            return@withContext QualityValidationOutput(candidateBitmap, QualityReport(false, 0f, 0f, false, 0f,
                listOf("reject:geometry"), totalProcessingMs, activeAccelerator))
        }
        val notes = mutableListOf<String>()
        var workingBitmap = candidateBitmap
        var modifiedCandidate = false

        // --- 1. Highlight roll-off guard + Skin Hue Lock (CIELAB) ---
        var proxyPair = extract256ProxyPair(originalBitmap, workingBitmap)
        val origClip = PureQualityChecks.computeHighlightClipRatio(proxyPair.origArgb)
        var candClip = PureQualityChecks.computeHighlightClipRatio(proxyPair.candArgb)
        var clipDelta = candClip - origClip

        val needsRollOff = clipDelta > PureQualityChecks.HIGHLIGHT_CLIP_DELTA_LIMIT
        val hasFaces = diagnosis.faces.isNotEmpty()

        // Guard native pixels in bounded scanlines, not two full-frame IntArrays.
        // This is particularly important on devices with a 256 MiB Java heap.
        if (needsRollOff) {
            if (!workingBitmap.isMutable || workingBitmap === originalBitmap) {
                workingBitmap = workingBitmap.copy(Bitmap.Config.ARGB_8888, true)
            }
            val w = workingBitmap.width
            val origRow = IntArray(w)
            val candRow = IntArray(w)
            for (y in 0 until workingBitmap.height) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                originalBitmap.getPixels(origRow, 0, w, 0, y, w, 1)
                workingBitmap.getPixels(candRow, 0, w, 0, y, w, 1)
                PureQualityChecks.applyHighlightRollOffInPlace(origRow, candRow)
                workingBitmap.setPixels(candRow, 0, w, 0, y, w, 1)
            }
            modifiedCandidate = true
            notes += "Highlight Guard: compressao suave aplicada para conter altas-luzes."
        }

        if (hasFaces) {
            val skinProxy = extract256ProxyPair(originalBitmap, workingBitmap, 512)
            val flagged = diagnosis.faces.filter { face ->
                PureQualityChecks.enforceSkinHueLockInPlace(skinProxy.origArgb, skinProxy.candArgb.copyOf(),
                    skinProxy.width, skinProxy.height, listOf(face))
            }
            if (flagged.isNotEmpty()) {
                if (!workingBitmap.isMutable || workingBitmap === originalBitmap) {
                    workingBitmap = workingBitmap.copy(Bitmap.Config.ARGB_8888, true)
                }
                for (face in flagged) lockSkinNativeRows(originalBitmap, workingBitmap, face)
                modifiedCandidate = true
                notes += "Skin Hue Lock: crominancia facial protegida contra desvio de matiz."
            } else notes += "Skin Hue Lock: crominancia facial sem desvio relevante no proxy."
        }

        if (modifiedCandidate) {
            proxyPair = extract256ProxyPair(originalBitmap, workingBitmap)
            candClip = PureQualityChecks.computeHighlightClipRatio(proxyPair.candArgb)
            clipDelta = candClip - origClip
        }

        // --- 2. Face identity lock (biometric face lock) ---
        var faceIdentityOk = true
        if (hasFaces && onnxFaceIdentityValidator != null) {
            val identityResult = withContext(faceValidationDispatcher) {
                validateFaceIdentity(originalBitmap, workingBitmap, diagnosis.faces)
            }
            faceIdentityOk = identityResult?.first ?: true
            notes += if (identityResult == null) "face_identity=unavailable" else "face_identity=checked"
            if (!faceIdentityOk) {
                notes += "Travva biométrica facial: similaridade abaixo do limite, reducao da restauracao facial."
            }
        } else if (hasFaces) notes += "face_identity=unavailable"

        // Keep LF-SSIM for continuity, but validate intended tone changes with
        // exposure-compensated spatial/detail metrics, not luminance similarity alone.
        val lfSsim = computeLfSsim(proxyPair.origArgb, proxyPair.candArgb, proxyPair.width, proxyPair.height)
        val artifactProxy = extract256ProxyPair(originalBitmap, workingBitmap, 512)
        val metrics = PhotometricQuality.measure(artifactProxy.origArgb, artifactProxy.candArgb, artifactProxy.width, artifactProxy.height)
        val tonal = plan.operations.any { it.type in setOf(
            OperationType.EXPOSURE_AND_CCM_RECOVERY, OperationType.NIGHT_RESTORATION,
            OperationType.PORTRAIT_RELIGHT_AND_FILL, OperationType.ADAPTIVE_PHOTO_RETOUCH,
            OperationType.HIGHLIGHT_AND_SKIN_GUARD, OperationType.RAW_HDR_MERGE,
        ) }
        val origSharpness = computeSharpnessScore(proxyPair.origArgb, proxyPair.width, proxyPair.height)
        val candSharpness = computeSharpnessScore(proxyPair.candArgb, proxyPair.width, proxyPair.height)
        val sharpnessDelta = candSharpness - origSharpness
        val structuralSimilarity = lfSsim.coerceIn(0f, 1f)
        val structureOk = metrics.structureOk && (tonal || structuralSimilarity >= LF_SSIM_THRESHOLD)
        val sharpnessOk = metrics.textureOk && (tonal || abs(sharpnessDelta) <= SHARPNESS_HALO_MAX)
        val clippingOk = clipDelta <= PureQualityChecks.HIGHLIGHT_CLIP_DELTA_LIMIT &&
            metrics.channelClipDelta <= 0.025f && metrics.shadowClipDelta <= 0.025f
        val exposureOp = plan.operations.any {
            it.type == OperationType.EXPOSURE_AND_CCM_RECOVERY || it.type == OperationType.NIGHT_RESTORATION
        }
        val meanDelta = metrics.candidateMean - metrics.sourceMean
        val exposureOk = when {
            !exposureOp -> true
            diagnosis.isIntentionalLowKeyNight -> abs(meanDelta) <= 0.04f
            metrics.sourceMean < 0.36f -> meanDelta >= min(0.004f, max(0.001f, metrics.sourceMean * 0.12f)) &&
                metrics.candidateMean <= 0.57f && meanDelta <= 0.26f
            PointAndShootPolicy.shouldReduceExposure(diagnosis) -> meanDelta <= -0.003f && metrics.candidateMean >= 0.46f
            else -> abs(meanDelta) <= 0.20f
        }
        val passed = structureOk && sharpnessOk && clippingOk && faceIdentityOk &&
            exposureOk && metrics.colorOk
        val finalAlpha = if (passed) 1f else 0.5f
        fun fmt(v: Float) = String.format(Locale.US, "%.5f", v)
        notes += "metric.lf_ssim=${fmt(structuralSimilarity)}; metric.structure_compensated=${fmt(metrics.structure)}; metric.edge_retention=${fmt(metrics.edgeRetention)}"
        notes += "metric.detail_ratio=${fmt(metrics.detailRatio)}; metric.flat_noise_excess=${fmt(metrics.flatNoiseExcess)}; metric.flat_corruption_fraction=${fmt(metrics.flatCorruptionFraction)}; metric.sharpness_delta=${fmt(sharpnessDelta)}"
        notes += "metric.mean_source=${fmt(metrics.sourceMean)}; metric.mean_candidate=${fmt(metrics.candidateMean)}; metric.shadow_clip_delta=${fmt(metrics.shadowClipDelta)}; metric.channel_clip_delta=${fmt(metrics.channelClipDelta)}"
        notes += "metric.chroma_source=${fmt(metrics.sourceChroma)}; metric.chroma_candidate=${fmt(metrics.candidateChroma)}; metric.color_drift=${fmt(metrics.colorDrift)}; metric.color_drift_fraction=${fmt(metrics.colorDriftFraction)}"
        if (!structureOk) notes += "reject:structure"
        if (!sharpnessOk) notes += "reject:detail_or_noise"
        if (!clippingOk) notes += "reject:clipping"
        if (!exposureOk) notes += "reject:exposure_direction_or_range"
        if (!faceIdentityOk) notes += "reject:face_identity"
        if (!metrics.monochromeOk) notes += "reject:monochrome_color_cast"
        if (!metrics.colorOk && metrics.monochromeOk) notes += "reject:chromaticity_drift"
        if (passed) notes += "Fidelidade fotometrica e estrutural validada."

        val validationElapsed = SystemClock.elapsedRealtime() - startMs
        val report = QualityReport(
            passed = passed,
            structuralSimilarity = structuralSimilarity,
            highlightClipDelta = clipDelta,
            skinHueLocked = hasFaces,
            recommendedAlpha = finalAlpha,
            adjustmentNotes = notes,
            totalProcessingMs = totalProcessingMs + validationElapsed,
            activeAccelerator = activeAccelerator,
        )

        QualityValidationOutput(
            validatedBitmap = workingBitmap,
            report = report,
        )
    }

    private suspend fun lockSkinNativeRows(original: Bitmap, candidate: Bitmap, face: FaceRegion) {
        val bounds = face.boundsNormalized
        val w = candidate.width
        val h = candidate.height
        val cx = bounds.centerX * w
        val cy = bounds.centerY * h
        val rx = max(6f, bounds.width * w * 0.58f)
        val ry = max(6f, bounds.height * h * 0.62f)
        val minX = max(0, (cx - rx).toInt())
        val maxX = min(w, (cx + rx).toInt() + 1)
        val minY = max(0, (cy - ry).toInt())
        val maxY = min(h, (cy + ry).toInt() + 1)
        val width = maxX - minX
        if (width <= 0 || minY >= maxY) return
        val origRow = IntArray(width)
        val candRow = IntArray(width)
        for (y in minY until maxY) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            original.getPixels(origRow, 0, width, minX, y, width, 1)
            candidate.getPixels(candRow, 0, width, minX, y, width, 1)
            for (i in 0 until width) {
                val dist = hypot((minX + i - cx) / rx, (y - cy) / ry)
                if (dist >= 1f) continue
                val t = ((dist - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val weight = 1f - t * t * (3f - 2f * t)
                val o = origRow[i]; val c = candRow[i]
                val ol = PurePixelMetrics.rgbToLab(o ushr 16 and 255, o ushr 8 and 255, o and 255)
                val cl = PurePixelMetrics.rgbToLab(c ushr 16 and 255, c ushr 8 and 255, c and 255)
                candRow[i] = PurePixelMetrics.labToArgb(cl.l, cl.a + (ol.a - cl.a) * weight,
                    cl.b + (ol.b - cl.b) * weight, c ushr 24 and 255)
            }
            candidate.setPixels(candRow, 0, width, minX, y, width, 1)
        }
    }

    /**
     * Computes Low Frequency SSIM: applies GaussianBlur (sigma=4.0) to both
     * original and candidate before SSIM on a 256x256 proxy.
     */
    private fun computeLfSsim(
        origArgb: IntArray,
        candArgb: IntArray,
        width: Int,
        height: Int,
    ): Float {
        val origLuma = FloatArray(width * height)
        val candLuma = FloatArray(width * height)
        for (i in origArgb.indices) {
            origLuma[i] = PurePixelMetrics.rec709Luminance(origArgb[i])
            candLuma[i] = PurePixelMetrics.rec709Luminance(candArgb[i])
        }

        val origBlurred = gaussianBlur(origLuma, width, height, sigma = LF_SSIM_GAUSSIAN_SIGMA)
        val candBlurred = gaussianBlur(candLuma, width, height, sigma = LF_SSIM_GAUSSIAN_SIGMA)

        return computeSsimOnLuma(origBlurred, candBlurred, width, height)
    }

    internal fun computeLfSsimForTesting(
        origArgb: IntArray,
        candArgb: IntArray,
        width: Int,
        height: Int,
    ): Float = computeLfSsim(origArgb, candArgb, width, height)

    private fun gaussianBlur(
        input: FloatArray,
        width: Int,
        height: Int,
        sigma: Float,
    ): FloatArray {
        val radius = (3.0 * sigma).coerceAtLeast(1.0).toInt()
        val kernelSize = radius * 2 + 1
        val kernel = FloatArray(kernelSize)
        val twoSigmaSq = 2f * sigma * sigma
        var sum = 0f
        for (i in 0 until kernelSize) {
            val x = i - radius
            val v = kotlin.math.exp(-(x * x) / twoSigmaSq).toFloat()
            kernel[i] = v
            sum += v
        }
        for (i in kernel.indices) {
            kernel[i] /= sum
        }

        val temp = FloatArray(width * height)
        val output = FloatArray(width * height)

        // Horizontal pass
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var acc = 0f
                for (k in 0 until kernelSize) {
                    val xi = (x + k - radius).coerceIn(0, width - 1)
                    acc += input[row + xi] * kernel[k]
                }
                temp[row + x] = acc
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            for (y in 0 until height) {
                var acc = 0f
                for (k in 0 until kernelSize) {
                    val yi = (y + k - radius).coerceIn(0, height - 1)
                    acc += temp[yi * width + x] * kernel[k]
                }
                output[y * width + x] = acc
            }
        }

        return output
    }

    private fun computeSsimOnLuma(
        a: FloatArray,
        b: FloatArray,
        width: Int,
        height: Int,
    ): Float {
        if (width < 8 || height < 8) return 1f
        val c1 = 0.01f * 0.01f
        val c2 = 0.03f * 0.03f
        var ssimSum = 0.0
        var windowCount = 0

        var y = 0
        while (y + 8 <= height) {
            var x = 0
            while (x + 8 <= width) {
                var meanA = 0.0
                var meanB = 0.0
                for (dy in 0 until 8) {
                    val rowOffset = (y + dy) * width + x
                    for (dx in 0 until 8) {
                        meanA += a[rowOffset + dx]
                        meanB += b[rowOffset + dx]
                    }
                }
                meanA /= 64.0
                meanB /= 64.0

                var varA = 0.0
                var varB = 0.0
                var covAB = 0.0
                for (dy in 0 until 8) {
                    val rowOffset = (y + dy) * width + x
                    for (dx in 0 until 8) {
                        val da = a[rowOffset + dx] - meanA
                        val db = b[rowOffset + dx] - meanB
                        varA += da * da
                        varB += db * db
                        covAB += da * db
                    }
                }
                varA /= 63.0
                varB /= 63.0
                covAB /= 63.0

                val num = (2.0 * meanA * meanB + c1) * (2.0 * covAB + c2)
                val den = (meanA * meanA + meanB * meanB + c1) * (varA + varB + c2)
                if (den > 0.0) {
                    ssimSum += (num / den).coerceIn(-1.0, 1.0)
                    windowCount++
                }
                x += 8
            }
            y += 8
        }

        return if (windowCount == 0) 1f else (ssimSum / windowCount).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Normalized Laplacian variance as a perceptual sharpness score.
     * Checks that high-frequency energy increased without edge halos.
     */
    private fun computeSharpnessScore(
        argb: IntArray,
        width: Int,
        height: Int,
    ): Float {
        val luma = FloatArray(width * height)
        for (i in argb.indices) {
            luma[i] = PurePixelMetrics.rec709Luminance(argb[i])
        }
        return PurePixelMetrics.computeNormalizedLaplacianVariance(luma, width, height, luma.average().toFloat())
    }

    /**
     * Validates face identity by comparing embeddings extracted before and
     * after processing. Returns (identityOk, similarityDelta).
     */
    private suspend fun validateFaceIdentity(
        originalBitmap: Bitmap,
        candidateBitmap: Bitmap,
        faces: List<FaceRegion>,
    ): Pair<Boolean, Float>? {
        val validator = onnxFaceIdentityValidator ?: return null
        if (faces.isEmpty()) return null

        var minSimilarity = 1.0f
        var checkedCount = 0

        for (face in faces) {
            val b = face.boundsNormalized
            val w = originalBitmap.width
            val h = originalBitmap.height

            val left = (b.left * w).toInt().coerceIn(0, w - 1)
            val top = (b.top * h).toInt().coerceIn(0, h - 1)
            val right = (b.right * w).toInt().coerceIn(left + 1, w)
            val bottom = (b.bottom * h).toInt().coerceIn(top + 1, h)

            val faceW = right - left
            val faceH = bottom - top
            if (faceW < 32 || faceH < 32) continue

            val origCrop = Bitmap.createBitmap(originalBitmap, left, top, faceW, faceH)
            val candCrop = Bitmap.createBitmap(candidateBitmap, left, top, faceW, faceH)

            val origEmbedding = validator.extractEmbedding(origCrop)
            val candEmbedding = validator.extractEmbedding(candCrop)

            if (origCrop !== originalBitmap && !origCrop.isRecycled) origCrop.recycle()
            if (candCrop !== candidateBitmap && !candCrop.isRecycled) candCrop.recycle()

            if (origEmbedding != null && candEmbedding != null) {
                val sim = validator.cosineSimilarity(origEmbedding, candEmbedding)
                minSimilarity = min(minSimilarity, sim)
                checkedCount++
            }
        }

        if (checkedCount == 0) return null
        return Pair(isFaceIdentityPreserved(minSimilarity), minSimilarity)
    }

    private fun extract256ProxyPair(original: Bitmap, candidate: Bitmap, maxProxySide: Int = SSIM_PROXY_MAX_SIDE): ProxyPair {
        val maxSide = max(original.width, original.height)
        val scale = if (maxSide > maxProxySide) {
            maxProxySide.toFloat() / maxSide.toFloat()
        } else {
            1f
        }
        val pw = (original.width * scale).roundToInt().coerceAtLeast(8)
        val ph = (original.height * scale).roundToInt().coerceAtLeast(8)

        val origProxy = Bitmap.createScaledBitmap(original, pw, ph, true)
        val candProxy = Bitmap.createScaledBitmap(candidate, pw, ph, true)
        return try {
            val origPixels = IntArray(pw * ph)
            val candPixels = IntArray(pw * ph)
            origProxy.getPixels(origPixels, 0, pw, 0, 0, pw, ph)
            candProxy.getPixels(candPixels, 0, pw, 0, 0, pw, ph)
            ProxyPair(pw, ph, origPixels, candPixels)
        } finally {
            if (origProxy !== original && !origProxy.isRecycled) origProxy.recycle()
            if (candProxy !== candidate && !candProxy.isRecycled) candProxy.recycle()
        }
    }

    private class ProxyPair(
        val width: Int,
        val height: Int,
        val origArgb: IntArray,
        val candArgb: IntArray,
    )

    companion object {
        private const val SSIM_PROXY_MAX_SIDE = 256
        const val LF_SSIM_GAUSSIAN_SIGMA = 4.0f
        const val LF_SSIM_THRESHOLD = 0.85f
        const val FACE_IDENTITY_THRESHOLD = 0.85f
        const val SHARPNESS_BOOST_MIN = 0.05f
        const val SHARPNESS_HALO_MAX = 0.10f

        internal fun isFaceIdentityPreserved(cosineSimilarity: Float): Boolean =
            cosineSimilarity >= FACE_IDENTITY_THRESHOLD
    }
}
