package com.nous.camera.engine

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SubjectMask
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AutomaticCandidateScoringTest {
    @Test
    fun backlitPortrait_requiresReadableSubjectAndPreservedBackground() {
        val diagnosis = diagnosis(0.36f, backlit = true)
        val original = IntArray(64) { index -> if (index % 8 < 4) gray(0.20f) else gray(0.78f) }
        val selectiveLift = IntArray(64) { index -> if (index % 8 < 4) gray(0.38f) else gray(0.78f) }
        val globalLift = IntArray(64) { index -> if (index % 8 < 4) gray(0.38f) else gray(0.96f) }
        val placebo = original.copyOf()

        assertThat(AutomaticCandidateScoring.isImprovement(original, selectiveLift, 8, 8, diagnosis)).isTrue()
        assertThat(AutomaticCandidateScoring.isImprovement(original, globalLift, 8, 8, diagnosis)).isFalse()
        assertThat(AutomaticCandidateScoring.isImprovement(original, placebo, 8, 8, diagnosis)).isFalse()
    }

    @Test
    fun lowLightRecovery_mustRaiseShadowsWithoutAddingNoiseOrClipping() {
        val diagnosis = diagnosis(0.18f).copy(isNightScene = true, shadowClipRatio = 0.10f, p05Luminance = 0.08f)
        val original = IntArray(64) { gray(0.18f) }
        val restrainedLift = IntArray(64) { gray(0.28f) }
        val noisyLift = IntArray(64) { index -> gray(if (index % 2 == 0) 0.19f else 0.38f) }
        val clippedLift = IntArray(64) { index -> if (index % 2 == 0) gray(0.20f) else 0xFFFFFFFF.toInt() }

        assertThat(AutomaticCandidateScoring.isImprovement(original, restrainedLift, 8, 8, diagnosis)).isTrue()
        assertThat(AutomaticCandidateScoring.isImprovement(original, noisyLift, 8, 8, diagnosis)).isFalse()
        assertThat(AutomaticCandidateScoring.isImprovement(original, clippedLift, 8, 8, diagnosis)).isFalse()
    }

    @Test
    fun alreadyGoodOrFailedSizedCandidatesPreserveOriginal() {
        val diagnosis = diagnosis(0.50f)
        val original = IntArray(64) { gray(0.50f) }
        assertThat(AutomaticCandidateScoring.isImprovement(original, original.copyOf(), 8, 8, diagnosis)).isFalse()
        assertThat(AutomaticCandidateScoring.isImprovement(original, IntArray(16), 8, 8, diagnosis)).isFalse()
    }

    @Test
    fun brightNoisyRestorationMustReduceNoiseWithoutChangingExposure() {
        val diagnosis = diagnosis(0.60f).copy(
            noiseEstimate = 0.035f,
            residualNoiseLevel = 0.035f,
            sceneProfile = SceneProfile.BALANCED,
            isNightScene = false,
        )
        val original = IntArray(64) { index -> gray(if (index % 2 == 0) 0.50f else 0.70f) }
        val denoised = IntArray(64) { gray(0.60f) }
        val denoisedAndBrightened = IntArray(64) { gray(0.66f) }

        assertThat(AutomaticCandidateScoring.isImprovement(original, denoised, 8, 8, diagnosis)).isTrue()
        assertThat(AutomaticCandidateScoring.isImprovement(original, denoisedAndBrightened, 8, 8, diagnosis)).isFalse()
    }

    private fun diagnosis(mean: Float, backlit: Boolean = false) = ImageDiagnosis(
        width = 8,
        height = 8,
        meanLuminance = mean,
        p05Luminance = 0.02f,
        p95Luminance = if (backlit) 0.78f else 0.9f,
        shadowClipRatio = 0.05f,
        highlightClipRatio = 0f,
        contrastSpan = 0.7f,
        sharpnessScore = 0.03f,
        noiseEstimate = 0.005f,
        labMeanA = 0f,
        labMeanB = 0f,
        saturationMean = 0.4f,
        faces = if (backlit) listOf(FaceRegion(NormalizedRect(0f, 0f, 0.5f, 1f), 0.20f, 12f, 18f)) else emptyList(),
        backgroundLuminance = if (backlit) 0.78f else mean,
        isIntentionalLowKeyNight = false,
        sceneProfile = if (backlit) SceneProfile.BACKLIT_PORTRAIT else SceneProfile.LOW_LIGHT,
        analysisDurationMs = 1L,
        subjectMask = if (backlit) SubjectMask(
            width = 8,
            height = 8,
            alpha = FloatArray(64) { if (it % 8 < 4) 1f else 0f },
            subjectLuminance = 0.20f,
            backgroundLuminance = 0.78f,
            coverageRatio = 0.5f,
        ) else null,
    )

    private fun gray(value: Float): Int {
        val channel = (value * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (channel shl 16) or (channel shl 8) or channel
    }
}
