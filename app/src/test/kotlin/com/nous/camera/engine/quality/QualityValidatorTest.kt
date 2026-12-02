package com.nous.camera.engine.quality

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.engine.analyzer.PurePixelMetrics
import com.nous.camera.engine.router.PureLabClahe
import kotlin.math.abs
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
}
