package com.nous.camera.engine.quality

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.QualityReport
import com.nous.camera.core.model.pipeline.QualityValidationOutput
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.engine.analyzer.PurePixelMetrics
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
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
 * Anti-degradation [QualityValidator] implementing Highlight Guard, Skin Hue Lock,
 * and 256p luminance SSIM verification.
 */
class DefaultQualityValidator : QualityValidator {

    override suspend fun validate(
        originalBitmap: Bitmap,
        candidateBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        activeAccelerator: String,
        totalProcessingMs: Long,
    ): QualityValidationOutput = withContext(Dispatchers.Default) {
        val startMs = SystemClock.elapsedRealtime()

        if (plan.isAlreadyBalanced || plan.operations.isEmpty()) {
            return@withContext QualityValidationOutput(
                validatedBitmap = candidateBitmap,
                report = QualityReport(
                    passed = true,
                    structuralSimilarity = 1f,
                    highlightClipDelta = 0f,
                    skinHueLocked = diagnosis.faces.isNotEmpty(),
                    recommendedAlpha = 1f,
                    adjustmentNotes = listOf("Foto preservada sem alterações."),
                    totalProcessingMs = totalProcessingMs,
                    activeAccelerator = activeAccelerator,
                ),
            )
        }

        val notes = mutableListOf<String>()
        var workingBitmap = candidateBitmap
        var modifiedCandidate = false

        var proxyPair = extract256ProxyPair(originalBitmap, workingBitmap)
        val origClip = PureQualityChecks.computeHighlightClipRatio(proxyPair.origArgb)
        var candClip = PureQualityChecks.computeHighlightClipRatio(proxyPair.candArgb)
        var clipDelta = candClip - origClip

        val needsRollOff = clipDelta > PureQualityChecks.HIGHLIGHT_CLIP_DELTA_LIMIT
        val hasFaces = diagnosis.faces.isNotEmpty()

        if (needsRollOff || hasFaces) {
            val w = workingBitmap.width
            val h = workingBitmap.height
            val origNative = IntArray(w * h)
            val candNative = IntArray(w * h)

            val scaledOrigForCompare = if (originalBitmap.width == w && originalBitmap.height == h) {
                originalBitmap
            } else {
                Bitmap.createScaledBitmap(originalBitmap, w, h, true)
            }
            try {
                scaledOrigForCompare.getPixels(origNative, 0, w, 0, 0, w, h)
                workingBitmap.getPixels(candNative, 0, w, 0, 0, w, h)

                if (needsRollOff) {
                    PureQualityChecks.applyHighlightRollOffInPlace(origNative, candNative)
                    modifiedCandidate = true
                    notes += "Highlight Guard: compressão suave aplicada para conter altas-luzes."
                }

                if (hasFaces) {
                    val restored = PureQualityChecks.enforceSkinHueLockInPlace(
                        originalArgb = origNative,
                        candidateArgb = candNative,
                        width = w,
                        height = h,
                        faces = diagnosis.faces,
                    )
                    if (restored) {
                        modifiedCandidate = true
                        notes += "Skin Hue Lock: crominância facial protegida contra desvio de matiz."
                    } else {
                        notes += "Skin Hue Lock: matiz de pele natural verificado."
                    }
                }

                if (modifiedCandidate) {
                    if (!workingBitmap.isMutable) {
                        workingBitmap = workingBitmap.copy(Bitmap.Config.ARGB_8888, true)
                    }
                    workingBitmap.setPixels(candNative, 0, w, 0, 0, w, h)
                }
            } finally {
                if (scaledOrigForCompare !== originalBitmap && !scaledOrigForCompare.isRecycled) {
                    scaledOrigForCompare.recycle()
                }
            }
        }

        if (modifiedCandidate) {
            proxyPair = extract256ProxyPair(originalBitmap, workingBitmap)
            candClip = PureQualityChecks.computeHighlightClipRatio(proxyPair.candArgb)
            clipDelta = candClip - origClip
        }

        val ssim = PurePixelMetrics.computeLuminanceSsim(
            originalArgb = proxyPair.origArgb,
            candidateArgb = proxyPair.candArgb,
            width = proxyPair.width,
            height = proxyPair.height,
        )

        val recommendedAlpha = PureQualityChecks.evaluateRecommendedAlpha(
            ssim = ssim,
            highlightClipDelta = clipDelta,
        )
        if (ssim < PureQualityChecks.SSIM_SAFETY_FLOOR) {
            notes += "Trava SSIM (${(ssim * 100).toInt()}%): intensidade recomendada reduzida para ${(recommendedAlpha * 100).toInt()}%."
        }
        if (notes.isEmpty()) {
            notes += "Fidelidade estrutural e altas-luzes validadas sem desvios."
        }

        val validationElapsed = SystemClock.elapsedRealtime() - startMs
        val report = QualityReport(
            passed = ssim >= 0.50f && clipDelta <= 0.06f,
            structuralSimilarity = ssim,
            highlightClipDelta = clipDelta,
            skinHueLocked = hasFaces,
            recommendedAlpha = recommendedAlpha,
            adjustmentNotes = notes,
            totalProcessingMs = totalProcessingMs + validationElapsed,
            activeAccelerator = activeAccelerator,
        )

        QualityValidationOutput(
            validatedBitmap = workingBitmap,
            report = report,
        )
    }

    private fun extract256ProxyPair(original: Bitmap, candidate: Bitmap): ProxyPair {
        val maxSide = max(original.width, original.height)
        val scale = if (maxSide > SSIM_PROXY_MAX_SIDE) {
            SSIM_PROXY_MAX_SIDE.toFloat() / maxSide.toFloat()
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
    }
}
