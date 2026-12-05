package com.nous.camera.engine.quality

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.engine.analyzer.PurePixelMetrics
import com.nous.camera.engine.router.CurveParameterMaps
import com.nous.camera.engine.router.NativeResolutionProcessor
import com.nous.camera.engine.router.OnnxFaceIdentityValidator
import com.nous.camera.engine.router.PureLabClahe
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class QualityValidatorTest {

    @Test
    fun highlightGuard_rollsOffBlownHighlightsWhenClipDeltaExceedsThreshold() {
        val w = 32
        val h = 32
        // Original has bright but unclipped highlights (Y = 215 < 247)
        val original = IntArray(w * h) { 0xFFD7D7D7.toInt() }
        // Candidate pushed highlights into clipping (Y = 254 > 247)
        val candidate = IntArray(w * h) { 0xFFFEFEFE.toInt() }

        val origClip = PureQualityChecks.computeHighlightClipRatio(original)
        val beforeClip = PureQualityChecks.computeHighlightClipRatio(candidate)
        assertThat(beforeClip - origClip).isGreaterThan(PureQualityChecks.HIGHLIGHT_CLIP_DELTA_LIMIT)

        PureQualityChecks.applyHighlightRollOffInPlace(original, candidate)

        val afterClip = PureQualityChecks.computeHighlightClipRatio(candidate)
        assertThat(afterClip).isLessThan(beforeClip)
    }

    @Test
    fun skinHueLock_restoresOriginalFacialChromaWhenShiftedTowardGreen() {
        val w = 40
        val h = 40
        // Natural warm skin tone (R=205, G=155, B=125)
        val original = IntArray(w * h) { (0xFF shl 24) or (205 shl 16) or (155 shl 8) or 125 }
        // Candidate shifted unnaturally green in the face region (R=155, G=210, B=130)
        val candidate = IntArray(w * h) { (0xFF shl 24) or (155 shl 16) or (210 shl 8) or 130 }
        val face = FaceRegion(
            boundsNormalized = NormalizedRect(0.20f, 0.20f, 0.80f, 0.80f),
            faceLuminance = 0.65f,
            skinChromaA = 14f,
            skinChromaB = 22f,
        )

        val restored = PureQualityChecks.enforceSkinHueLockInPlace(
            originalArgb = original,
            candidateArgb = candidate,
            width = w,
            height = h,
            faces = listOf(face),
        )

        assertThat(restored).isTrue()
        val centerIdx = (h / 2) * w + (w / 2)
        val origLab = PurePixelMetrics.rgbToLab(205, 155, 125)
        val lockedPx = candidate[centerIdx]
        val lockedLab = PurePixelMetrics.rgbToLab(
            (lockedPx ushr 16) and 0xFF,
            (lockedPx ushr 8) and 0xFF,
            lockedPx and 0xFF,
        )
        // Chroma a* and b* restored close to original natural skin while keeping candidate L*
        assertThat(abs(lockedLab.a - origLab.a)).isLessThan(1.5f)
        assertThat(abs(lockedLab.b - origLab.b)).isLessThan(1.5f)
    }

    @Test
    fun evaluateRecommendedAlpha_lowersAlphaWhenSsimBelowFloorOrHighlightsClipped() {
        val healthy = PureQualityChecks.evaluateRecommendedAlpha(ssim = 0.90f, highlightClipDelta = 0.005f)
        val lowSsim = PureQualityChecks.evaluateRecommendedAlpha(ssim = 0.54f, highlightClipDelta = 0.005f)
        val clipped = PureQualityChecks.evaluateRecommendedAlpha(ssim = 0.88f, highlightClipDelta = 0.08f)

        assertThat(healthy).isEqualTo(1.0f)
        assertThat(lowSsim).isLessThan(0.85f)
        assertThat(clipped).isLessThan(0.85f)
    }

    @Test
    fun qualityGate_regressionLocksLfSsimBlurAndFaceIdentityThreshold() {
        assertThat(DefaultQualityValidator.LF_SSIM_GAUSSIAN_SIGMA).isEqualTo(4.0f)
        assertThat(DefaultQualityValidator.LF_SSIM_THRESHOLD).isEqualTo(0.85f)
        assertThat(DefaultQualityValidator.FACE_IDENTITY_THRESHOLD).isEqualTo(0.85f)

        val width = 64
        val height = 64
        val original = IntArray(width * height) { 0xFF808080.toInt() }
        val highFrequencyCandidate = IntArray(width * height) { index ->
            val checker = ((index % width) + (index / width)) % 2 == 0
            if (checker) 0xFF404040.toInt() else 0xFFC0C0C0.toInt()
        }
        val lowFrequencySimilarity = DefaultQualityValidator(null).computeLfSsimForTesting(
            original,
            highFrequencyCandidate,
            width,
            height,
        )
        assertThat(lowFrequencySimilarity).isAtLeast(DefaultQualityValidator.LF_SSIM_THRESHOLD)

        val identityValidator = OnnxFaceIdentityValidator { null }
        try {
            val reference = floatArrayOf(1f, 0f)
            val atThreshold = floatArrayOf(0.85f, sqrt(1f - 0.85f * 0.85f))
            val belowThreshold = floatArrayOf(0.849f, sqrt(1f - 0.849f * 0.849f))

            assertThat(identityValidator.cosineSimilarity(reference, atThreshold))
                .isWithin(0.0001f)
                .of(0.85f)
            assertThat(
                DefaultQualityValidator.isFaceIdentityPreserved(
                    identityValidator.cosineSimilarity(reference, atThreshold),
                ),
            ).isTrue()
            assertThat(
                DefaultQualityValidator.isFaceIdentityPreserved(
                    identityValidator.cosineSimilarity(reference, belowThreshold),
                ),
            ).isFalse()
        } finally {
            identityValidator.close()
        }
    }

    @Test
    fun pureLabClahe_enhancesLuminanceContrastWhilePreservingNeutralChroma() = runTest {
        val w = 32
        val h = 32
        // Low-contrast neutral gray gradient (R=G=B in 95..145)
        val argb = IntArray(w * h) { idx ->
            val v = 95 + ((idx % w) * 50) / w
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val beforeMetrics = PurePixelMetrics.analyzePixels(argb, w, h)
        PureLabClahe.applyInPlace(argb, w, h, clipLimit = 1.6f)
        val afterMetrics = PurePixelMetrics.analyzePixels(argb, w, h)

        assertThat(afterMetrics.contrastSpan).isGreaterThan(beforeMetrics.contrastSpan)
        // Neutral a* and b* must remain near zero
        assertThat(abs(afterMetrics.labMeanA)).isLessThan(1.5f)
        assertThat(abs(afterMetrics.labMeanB)).isLessThan(1.5f)
    }

    @Test
    fun tonalSCurve_expandsMidtoneSeparationWhilePreservingHighlightHeadroom() = runTest {
        val w = 64
        val h = 16
        val argb = IntArray(w * h) { idx ->
            val x = idx % w
            val v = when {
                x < 20 -> 82
                x < 44 -> 160
                else -> 232
            }
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val lowMidBefore = PurePixelMetrics.rec709Luminance(argb[8 * w + 10])
        val highMidBefore = PurePixelMetrics.rec709Luminance(argb[8 * w + 32])
        val separationBefore = highMidBefore - lowMidBefore

        val processor = NativeResolutionProcessor()
        processor.applyTonalSCurveAndPresence(argb, w, h, strength = 0.85f)

        val lowMidAfter = PurePixelMetrics.rec709Luminance(argb[8 * w + 10])
        val highMidAfter = PurePixelMetrics.rec709Luminance(argb[8 * w + 32])
        val separationAfter = highMidAfter - lowMidAfter
        val highlightAfter = PurePixelMetrics.rec709Luminance(argb[8 * w + 54])

        assertThat(separationAfter).isGreaterThan(separationBefore)
        assertThat(highlightAfter).isLessThan(0.96f)
        assertThat(PureQualityChecks.computeHighlightClipRatio(argb)).isEqualTo(0f)
    }

    @Test
    fun selectiveColorVibrance_boostsMutedColorsAndProtectsSkinCorridor() = runTest {
        val w = 48
        val h = 24
        val mutedColor = (0xFF shl 24) or (96 shl 16) or (122 shl 8) or 98
        val skinColor = (0xFF shl 24) or (205 shl 16) or (155 shl 8) or 125
        val argb = IntArray(w * h) { idx ->
            if (idx % w < w / 2) mutedColor else skinColor
        }
        val face = FaceRegion(
            boundsNormalized = NormalizedRect(0.50f, 0.0f, 1.0f, 1.0f),
            faceLuminance = 0.65f,
            skinChromaA = 14f,
            skinChromaB = 22f,
        )

        val mutedBefore = PurePixelMetrics.rgbToLab(96, 122, 98)
        val mutedChromaBefore = hypot(mutedBefore.a, mutedBefore.b)
        val skinBefore = PurePixelMetrics.rgbToLab(205, 155, 125)

        val processor = NativeResolutionProcessor()
        processor.applySelectiveColorVibrance(argb, w, h, faces = listOf(face), strength = 0.90f)

        val mutedPx = argb[(h / 2) * w + (w / 4)]
        val mutedAfter = PurePixelMetrics.rgbToLab(
            (mutedPx ushr 16) and 0xFF,
            (mutedPx ushr 8) and 0xFF,
            mutedPx and 0xFF,
        )
        val mutedChromaAfter = hypot(mutedAfter.a, mutedAfter.b)

        val skinPx = argb[(h / 2) * w + (3 * w / 4)]
        val skinAfter = PurePixelMetrics.rgbToLab(
            (skinPx ushr 16) and 0xFF,
            (skinPx ushr 8) and 0xFF,
            skinPx and 0xFF,
        )
        val skinDeltaAb = hypot(skinAfter.a - skinBefore.a, skinAfter.b - skinBefore.b)

        assertThat(mutedChromaAfter).isGreaterThan(mutedChromaBefore + 1.5f)
        assertThat(skinDeltaAb).isLessThan(1.5f)
        assertThat(mutedChromaAfter - mutedChromaBefore).isGreaterThan(skinDeltaAb * 2f)
    }

    @Test
    fun guidedUpsampling_avoidsBrightSkyHaloNearDarkEdge() = runTest {
        val w = 64
        val h = 32
        val darkPx = (0xFF shl 24) or (20 shl 16) or (20 shl 8) or 20
        val skyPx = (0xFF shl 24) or (215 shl 16) or (215 shl 8) or 215
        val argb = IntArray(w * h) { idx ->
            if (idx % w < w / 2) darkPx else skyPx
        }

        val pW = 16
        val pH = 16
        val inputRgb = FloatArray(pW * pH * 3)
        val enhancedRgb = FloatArray(pW * pH * 3)
        for (py in 0 until pH) {
            for (px in 0 until pW) {
                val base = (py * pW + px) * 3
                val isDark = px < pW / 2
                val inVal = if (isDark) 20f / 255f else 215f / 255f
                val enhVal = if (isDark) 60f / 255f else 215f / 255f
                inputRgb[base] = inVal
                inputRgb[base + 1] = inVal
                inputRgb[base + 2] = inVal
                enhancedRgb[base] = enhVal
                enhancedRgb[base + 1] = enhVal
                enhancedRgb[base + 2] = enhVal
            }
        }

        val curveMaps = CurveParameterMaps(
            width = pW,
            height = pH,
            maps = Array(8) { FloatArray(pW * pH) },
            activeAccelerator = "Test-Guided",
            inferenceDurationMs = 1L,
            enhancedRgb512 = enhancedRgb,
            inputRgb512 = inputRgb,
        )

        val processor = NativeResolutionProcessor()
        processor.applyZeroDceCurveMaps(argb, w, h, curveMaps)

        val darkEdgeLuma = PurePixelMetrics.rec709Luminance(argb[(h / 2) * w + (w / 2 - 1)])
        val skyEdgeLuma = PurePixelMetrics.rec709Luminance(argb[(h / 2) * w + (w / 2)])
        val skyInteriorLuma = PurePixelMetrics.rec709Luminance(argb[(h / 2) * w + (w - 8)])

        assertThat(darkEdgeLuma).isGreaterThan(0.16f)
        assertThat(skyEdgeLuma - skyInteriorLuma).isLessThan(0.08f)
        assertThat(PureQualityChecks.computeHighlightClipRatio(argb)).isEqualTo(0f)
    }
}
