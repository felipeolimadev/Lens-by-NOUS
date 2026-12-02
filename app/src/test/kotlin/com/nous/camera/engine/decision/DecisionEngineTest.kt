package com.nous.camera.engine.decision

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.engine.FakeImageAnalyzer
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class DecisionEngineTest {

    private val engine = DecisionEngine()

    @Test
    fun balancedPhoto_returnsEmptyOperationsAndFullSkippedAuditTrail() {
        val balanced = FakeImageAnalyzer.defaultBalancedDiagnosis()

        val plan = engine.createPlan(balanced)

        assertThat(plan.isAlreadyBalanced).isTrue()
        assertThat(plan.operations).isEmpty()
        assertThat(plan.skipped.map { it.type }).containsExactlyElementsIn(OperationType.entries)
        assertNoEmDash(plan)
    }

    @Test
    fun backlitPortrait_selectsPortraitSelectiveFillAndProtectsBrightBackground() {
        val backlit = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.50f,
            backgroundLuminance = 0.72f,
            faces = listOf(
                FaceRegion(
                    boundsNormalized = NormalizedRect(0.35f, 0.25f, 0.65f, 0.65f),
                    faceLuminance = 0.22f,
                    skinChromaA = 12f,
                    skinChromaB = 18f,
                ),
            ),
            sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
        )

        val plan = engine.createPlan(backlit)

        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).contains(OperationType.PORTRAIT_SELECTIVE_FILL)
        // Background is already well lit (0.72), so global exposure lift must be skipped.
        assertThat(opTypes).doesNotContain(OperationType.EXPOSURE_CURVE_RECOVERY)
        val fillOp = plan.operations.first { it.type == OperationType.PORTRAIT_SELECTIVE_FILL }
        assertThat(fillOp.strength).isGreaterThan(0.4f)
        assertNoEmDash(plan)
    }

    @Test
    fun lowLightNoisyScene_selectsExposureCurveRecoveryAndShadowChromaDenoise() {
        val lowLight = ImageDiagnosis(
            width = 4000,
            height = 3000,
            meanLuminance = 0.16f,
            p05Luminance = 0.02f,
            p95Luminance = 0.42f,
            shadowClipRatio = 0.28f,
            highlightClipRatio = 0.0f,
            contrastSpan = 0.40f,
            sharpnessScore = 0.008f,
            noiseEstimate = 0.026f,
            labMeanA = 2.0f,
            labMeanB = 4.0f,
            saturationMean = 0.24f,
            faces = emptyList(),
            backgroundLuminance = 0.16f,
            isIntentionalLowKeyNight = false,
            sceneProfile = SceneProfile.LOW_LIGHT,
            analysisDurationMs = 14L,
        )

        val plan = engine.createPlan(lowLight)

        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).containsAtLeast(
            OperationType.EXPOSURE_CURVE_RECOVERY,
            OperationType.SHADOW_CHROMA_DENOISE,
        )
        // High noise should prevent micro-sharpening from amplifying grain.
        assertThat(opTypes).doesNotContain(OperationType.OPTICAL_MICRO_SHARPEN)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.OPTICAL_MICRO_SHARPEN)
        assertNoEmDash(plan)
    }

    @Test
    fun intentionalLowKeyNight_preservesShadowsWithoutGlobalExposureOrClahe() {
        val lowKeyNight = ImageDiagnosis(
            width = 4000,
            height = 3000,
            meanLuminance = 0.14f,
            p05Luminance = 0.0f,
            p95Luminance = 0.86f,
            shadowClipRatio = 0.58f,
            highlightClipRatio = 0.01f,
            contrastSpan = 0.86f,
            sharpnessScore = 0.018f,
            noiseEstimate = 0.009f,
            labMeanA = 1.5f,
            labMeanB = -3.0f,
            saturationMean = 0.35f,
            faces = listOf(
                FaceRegion(
                    boundsNormalized = NormalizedRect(0.4f, 0.3f, 0.6f, 0.6f),
                    faceLuminance = 0.48f,
                    skinChromaA = 11f,
                    skinChromaB = 15f,
                ),
            ),
            backgroundLuminance = 0.09f,
            isIntentionalLowKeyNight = true,
            sceneProfile = SceneProfile.LOW_KEY_NIGHT,
            analysisDurationMs = 13L,
        )

        val plan = engine.createPlan(lowKeyNight)

        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).doesNotContain(OperationType.EXPOSURE_CURVE_RECOVERY)
        assertThat(opTypes).doesNotContain(OperationType.LOCAL_CONTRAST_LAB_CLAHE)
        assertThat(plan.skipped.map { it.type }).containsAtLeast(
            OperationType.EXPOSURE_CURVE_RECOVERY,
            OperationType.LOCAL_CONTRAST_LAB_CLAHE,
        )
        assertNoEmDash(plan)
    }

    @Test
    fun warmCastFlatCleanScene_selectsWhiteBalanceClaheAndMicroSharpen() {
        val indoorFlat = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.48f,
            contrastSpan = 0.24f,
            labMeanA = -1.0f,
            labMeanB = 18.0f,
            sharpnessScore = 0.005f,
            noiseEstimate = 0.006f,
            sceneProfile = SceneProfile.WARM_COOL_CAST,
        )

        val plan = engine.createPlan(indoorFlat)

        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).containsAtLeast(
            OperationType.WHITE_BALANCE_NEUTRALIZATION,
            OperationType.LOCAL_CONTRAST_LAB_CLAHE,
            OperationType.OPTICAL_MICRO_SHARPEN,
        )
        assertThat(plan.operations.size + plan.skipped.size).isEqualTo(OperationType.entries.size)
        assertNoEmDash(plan)
    }

    private fun assertNoEmDash(plan: EnhancementPlan) {
        val emDash = "\u2014"
        assertThat(plan.summaryLabel).doesNotContain(emDash)
        plan.operations.forEach { op ->
            assertThat(op.rationale).doesNotContain(emDash)
        }
        plan.skipped.forEach { sk ->
            assertThat(sk.reason).doesNotContain(emDash)
        }
    }
}
