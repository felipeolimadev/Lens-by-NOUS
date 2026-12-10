package com.nous.camera.engine.decision

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SubjectMask
import com.nous.camera.engine.FakeImageAnalyzer
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class PointAndShootPolicyTest {
    private val baseline = FakeImageAnalyzer.defaultBalancedDiagnosis()
    private val legacy = DecisionEngine()
    private fun plan(diagnosis: com.nous.camera.core.model.ImageDiagnosis) =
        PointAndShootPolicy.refine(diagnosis, legacy.createPlan(diagnosis))
    private fun types(diagnosis: com.nous.camera.core.model.ImageDiagnosis) =
        plan(diagnosis).operations.map { it.type }

    @Test fun balancedSceneIsPreserved() {
        assertThat(plan(baseline).isAlreadyBalanced).isTrue()
        assertThat(types(baseline)).isEmpty()
    }

    @Test fun intentionalNightPreservesDarkBackground() {
        val night = baseline.copy(meanLuminance = 0.14f, isNightScene = true,
            isIntentionalLowKeyNight = true, noiseEstimate = 0.005f)
        assertThat(types(night)).isEmpty()
    }

    @Test fun backlitFaceNeverReceivesCompetingGlobalExposure() {
        val d = baseline.copy(meanLuminance = 0.27f, p95Luminance = 0.78f,
            backgroundLuminance = 0.78f, isNightScene = true,
            faces = listOf(FaceRegion(NormalizedRect(0.3f, 0.2f, 0.7f, 0.6f), 0.18f, 12f, 18f)),
            sceneProfile = SceneProfile.BACKLIT_PORTRAIT)
        assertThat(types(d)).contains(OperationType.PORTRAIT_RELIGHT_AND_FILL)
        assertThat(types(d)).containsNoneOf(OperationType.EXPOSURE_AND_CCM_RECOVERY,
            OperationType.NIGHT_RESTORATION, OperationType.ADAPTIVE_PHOTO_RETOUCH)
    }

    @Test fun subjectMaskCanTriggerFillWithoutDetectedFace() {
        val d = baseline.copy(faces = emptyList(), subjectMask = SubjectMask(
            2, 2, floatArrayOf(1f, 0f, 1f, 0f), 0.18f, 0.80f, 0.5f))
        assertThat(types(d)).contains(OperationType.PORTRAIT_RELIGHT_AND_FILL)
    }

    @Test fun darkSceneStillHasRouteWithoutInstalledModels() {
        val d = baseline.copy(meanLuminance = 0.20f, p95Luminance = 0.52f,
            isNightScene = true, nightConfidence = 0.8f, adaptivePhotoRecipe = null)
        assertThat(types(d)).contains(OperationType.NIGHT_RESTORATION)
    }

    @Test fun noisyPhotoUsesNonGenerativeDenoise() {
        val d = baseline.copy(noiseEstimate = 0.035f, sharpnessScore = 0.006f)
        assertThat(types(d)).contains(OperationType.RESIDUAL_DENOISE)
        assertThat(types(d)).containsNoneOf(OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
            OperationType.FACE_DETAIL_RESTORATION, OperationType.FREQUENCY_SEPARATION_FUSION)
    }

    @Test fun intentionalColorIsNotNeutralizedFromGlobalLabMean() {
        val d = baseline.copy(labMeanA = 20f, labMeanB = 25f)
        assertThat(types(d)).containsNoneOf(OperationType.NEURAL_AWB,
            OperationType.MASKED_3D_LUT_GRADING)
    }

    @Test fun wellLitPortraitOnDarkBackdropIsNotGloballyBrightened() {
        val d = baseline.copy(meanLuminance = 0.25f, p95Luminance = 0.73f,
            backgroundLuminance = 0.12f, contrastSpan = 0.70f,
            faces = listOf(FaceRegion(NormalizedRect(0.3f, 0.2f, 0.7f, 0.6f), 0.56f, 0f, 0f)))
        assertThat(types(d)).containsNoneOf(OperationType.EXPOSURE_AND_CCM_RECOVERY,
            OperationType.NIGHT_RESTORATION, OperationType.PORTRAIT_RELIGHT_AND_FILL)
    }

    @Test fun broadOverexposureHasAConsistentDarkeningRoute() {
        val d = baseline.copy(meanLuminance = 0.70f, p05Luminance = 0.30f, highlightClipRatio = 0.13f)
        assertThat(PointAndShootPolicy.shouldReduceExposure(d)).isTrue()
        assertThat(types(d)).contains(OperationType.EXPOSURE_AND_CCM_RECOVERY)
    }

    @Test fun brightLocalHighlightsAloneDoNotProveGlobalOverexposure() {
        val d = baseline.copy(meanLuminance = 0.55f, p05Luminance = 0.19f, highlightClipRatio = 0.20f)
        assertThat(PointAndShootPolicy.shouldReduceExposure(d)).isFalse()
        assertThat(types(d)).doesNotContain(OperationType.EXPOSURE_AND_CCM_RECOVERY)
    }

    @Test fun auditTrailHasEachOperationExactlyOnce() {
        val d = baseline.copy(hasRawBurst = true, noiseEstimate = 0.035f)
        val p = plan(d)
        assertThat(p.operations.map { it.type } + p.skipped.map { it.type })
            .containsExactlyElementsIn(OperationType.entries)
        assertThat(p.operations.map { it.type }).contains(OperationType.RAW_HDR_MERGE)
    }
}
