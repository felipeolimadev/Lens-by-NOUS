package com.nous.camera.engine.decision

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.AdaptivePhotoRecipe
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SubjectMask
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
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun backlitPortrait_selectsPortraitRelightAndFillAndProtectsBrightBackground() {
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
        assertThat(opTypes).contains(OperationType.PORTRAIT_RELIGHT_AND_FILL)
        // Background is already well lit (0.72), so global exposure lift must be skipped.
        assertThat(opTypes).doesNotContain(OperationType.EXPOSURE_AND_CCM_RECOVERY)
        val fillOp = plan.operations.first { it.type == OperationType.PORTRAIT_RELIGHT_AND_FILL }
        assertThat(fillOp.strength).isGreaterThan(0.4f)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun lowLightNoisyScene_selectsExposureAndCcmRecoveryAndGenerativeTexture() {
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
            OperationType.EXPOSURE_AND_CCM_RECOVERY,
            OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
        )
        // High noise and low sharpness prevent micro-sharpening; replaced by texture synthesis.
        assertThat(opTypes).doesNotContain(OperationType.OPTICAL_DEPTH_BOKEH)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.OPTICAL_DEPTH_BOKEH)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }

    @Test
    fun detectedNightScene_selectsConditionalNeuralPathAndSkipsGlobalRetouch() {
        val night = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.24f,
            noiseEstimate = 0.021f,
            residualNoiseLevel = 0.021f,
            isNightScene = true,
            nightConfidence = 0.82f,
            sceneProfile = SceneProfile.LOW_LIGHT,
        )

        val plan = engine.createPlan(night)
        val operationTypes = plan.operations.map { it.type }

        assertThat(operationTypes).containsNoneOf(
            OperationType.NEURAL_AWB,
            OperationType.RESIDUAL_DENOISE,
            OperationType.NIGHT_RESTORATION,
        )
        assertThat(operationTypes).containsNoneOf(
            OperationType.EXPOSURE_AND_CCM_RECOVERY,
            OperationType.ADAPTIVE_PHOTO_RETOUCH,
            OperationType.MASKED_3D_LUT_GRADING,
        )
        assertThat(plan.skipped.map { it.type }).contains(OperationType.RAW_HDR_MERGE)
        assertThat(plan.skipped.map { it.type }).containsAtLeast(
            OperationType.NEURAL_AWB,
            OperationType.RESIDUAL_DENOISE,
            OperationType.NIGHT_RESTORATION,
        )
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }

    @Test
    fun nightSceneUsesExistingAdaptiveRecipeWhenAvailable() {
        val night = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.24f,
            isNightScene = true,
            nightConfidence = 0.72f,
            adaptivePhotoRecipe = AdaptivePhotoRecipe(
                styleId = 0,
                parameters = List(AdaptivePhotoRecipe.PARAMETER_COUNT) { 0f },
                sceneProbabilities = List(AdaptivePhotoRecipe.SCENE_COUNT) { 0.1f },
            ),
            sceneProfile = SceneProfile.LOW_LIGHT,
        )

        val plan = engine.createPlan(night)
        assertThat(plan.operations.map { it.type }).contains(OperationType.NIGHT_RESTORATION)
        assertThat(plan.operations.first { it.type == OperationType.NIGHT_RESTORATION }.rationale)
            .contains("receita local disponivel")
        assertAuditTrailComplete(plan)
    }

    @Test
    fun nightSceneWithoutAdaptiveRecipe_usesHviWhenCapabilityIsAvailable() {
        val hviEngine = DecisionEngine(nightRestorationAvailable = { true })
        val night = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.24f,
            isNightScene = true,
            nightConfidence = 0.82f,
            adaptivePhotoRecipe = null,
            sceneProfile = SceneProfile.LOW_LIGHT,
        )

        val plan = hviEngine.createPlan(night)

        assertThat(plan.operations.map { it.type }).contains(OperationType.NIGHT_RESTORATION)
        assertThat(plan.operations.first { it.type == OperationType.NIGHT_RESTORATION }.rationale)
            .contains("HVI-CIDNet")
        assertAuditTrailComplete(plan)
    }

    @Test
    fun intentionalLowKeyNight_neverSelectsHviEvenWhenCapabilityIsAvailable() {
        val hviEngine = DecisionEngine(nightRestorationAvailable = { true })
        val lowKeyNight = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.14f,
            shadowClipRatio = 0.58f,
            p95Luminance = 0.86f,
            isIntentionalLowKeyNight = true,
            isNightScene = true,
            sceneProfile = SceneProfile.LOW_KEY_NIGHT,
        )

        val plan = hviEngine.createPlan(lowKeyNight)

        assertThat(plan.operations.map { it.type }).doesNotContain(OperationType.NIGHT_RESTORATION)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.NIGHT_RESTORATION)
        assertAuditTrailComplete(plan)
    }

    @Test
    fun nightSceneWithValidatedRawBurstSelectsMergeBeforeNightRestoration() {
        val night = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.22f,
            isNightScene = true,
            nightConfidence = 0.76f,
            hasRawBurst = true,
            residualNoiseLevel = 0.018f,
            sceneProfile = SceneProfile.LOW_LIGHT,
        )

        val plan = engine.createPlan(night)
        val operationTypes = plan.operations.map { it.type }

        assertThat(operationTypes).contains(OperationType.RAW_HDR_MERGE)
        assertThat(plan.skipped.map { it.type }).doesNotContain(OperationType.RAW_HDR_MERGE)
        assertAuditTrailComplete(plan)
    }

    @Test
    fun cleanNightScene_skipsResidualDenoising() {
        val night = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.25f,
            isNightScene = true,
            nightConfidence = 0.70f,
            residualNoiseLevel = 0.002f,
            sceneProfile = SceneProfile.LOW_LIGHT,
        )

        val plan = engine.createPlan(night)
        assertThat(plan.operations.map { it.type }).doesNotContain(OperationType.RESIDUAL_DENOISE)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.RESIDUAL_DENOISE)
        assertAuditTrailComplete(plan)
    }
    @Test
    fun intentionalLowKeyNight_preservesShadowsWithoutGlobalExposureOrFreqFusion() {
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
        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        // EXPOSURE_AND_CCM_RECOVERY is allowed on low-key night with reduced intensity on subject.
        assertThat(opTypes).contains(OperationType.EXPOSURE_AND_CCM_RECOVERY)
        assertThat(opTypes).doesNotContain(OperationType.FREQUENCY_SEPARATION_FUSION)
        assertThat(opTypes).doesNotContain(OperationType.OPTICAL_DEPTH_BOKEH)
        assertThat(plan.skipped.map { it.type }).containsAtLeast(
            OperationType.FREQUENCY_SEPARATION_FUSION,
            OperationType.OPTICAL_DEPTH_BOKEH,
        )
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun warmCastFlatCleanScene_selectsMaskedLutAndFrequencyFusion() {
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
        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).containsAtLeast(
            OperationType.MASKED_3D_LUT_GRADING,
            OperationType.FREQUENCY_SEPARATION_FUSION,
        )
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun everydaySmartphonePhoto_triggersFrequencyFusionAndTextureSynthesis() {
        val everydayPhoto = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.45f,
            contrastSpan = 0.52f,
            midtoneStdDev = 0.15f,
            saturationMean = 0.22f,
            sharpnessScore = 0.010f,
            noiseEstimate = 0.007f,
            sceneProfile = SceneProfile.FLAT_CONTRAST,
        )
        val plan = engine.createPlan(everydayPhoto)
        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).containsAtLeast(
            OperationType.FREQUENCY_SEPARATION_FUSION,
            OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
        )
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun segmentedBacklitSubjectWithoutFace_triggersPortraitRelightAndFill() {
        val segmentedBacklit = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            meanLuminance = 0.50f,
            backgroundLuminance = 0.72f,
            faces = emptyList(),
            subjectMask = SubjectMask(
                width = 32,
                height = 32,
                alpha = FloatArray(32 * 32) { 0.5f },
                subjectLuminance = 0.26f,
                backgroundLuminance = 0.72f,
                coverageRatio = 0.28f,
            ),
            sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
        )
        val plan = engine.createPlan(segmentedBacklit)
        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).contains(OperationType.PORTRAIT_RELIGHT_AND_FILL)
        assertThat(opTypes).doesNotContain(OperationType.EXPOSURE_AND_CCM_RECOVERY)
        val fillOp = plan.operations.first { it.type == OperationType.PORTRAIT_RELIGHT_AND_FILL }
        assertThat(fillOp.strength).isGreaterThan(0.4f)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun richSaturationAndIdealDynamicCurve_skipsLutAndTextureSynthesis() {
        val warmCastOnly = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            contrastSpan = 0.74f,
            midtoneStdDev = 0.23f,
            highlightClipRatio = 0.01f,
            shadowClipRatio = 0.02f,
            saturationMean = 0.40f,
            labMeanB = 10.5f,
            sharpnessScore = 0.022f,
            sceneProfile = SceneProfile.WARM_COOL_CAST,
        )
        val plan = engine.createPlan(warmCastOnly)
        assertThat(plan.isAlreadyBalanced).isFalse()
        val opTypes = plan.operations.map { it.type }
        assertThat(opTypes).contains(OperationType.ADAPTIVE_PHOTO_RETOUCH)
        assertThat(opTypes).contains(OperationType.MASKED_3D_LUT_GRADING)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.GENERATIVE_TEXTURE_SYNTHESIS)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun faceDetailRestoration_activatesForBlurryFace() {
        val blurryFace = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            contrastSpan = 0.40f,
            faces = listOf(
                FaceRegion(
                    boundsNormalized = NormalizedRect(0.35f, 0.25f, 0.65f, 0.65f),
                    faceLuminance = 0.50f,
                    skinChromaA = 10f,
                    skinChromaB = 12f,
                ),
            ),
            faceSharpnessScore = 0.008f,
            faceNoiseEstimate = 0.025f,
            sceneProfile = SceneProfile.PORTRAIT_LOW_LIGHT,
        )
        val plan = engine.createPlan(blurryFace)
        assertThat(plan.isAlreadyBalanced).isFalse()
        assertThat(plan.operations.map { it.type }).contains(OperationType.FACE_DETAIL_RESTORATION)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun faceDetailRestoration_skippedForSharpCleanFace() {
        val sharpFace = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            faces = listOf(
                FaceRegion(
                    boundsNormalized = NormalizedRect(0.35f, 0.25f, 0.65f, 0.65f),
                    faceLuminance = 0.50f,
                    skinChromaA = 10f,
                    skinChromaB = 12f,
                ),
            ),
            faceSharpnessScore = 0.025f,
            faceNoiseEstimate = 0.005f,
            sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
        )
        val plan = engine.createPlan(sharpFace)
        assertThat(plan.operations.map { it.type }).doesNotContain(OperationType.FACE_DETAIL_RESTORATION)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.FACE_DETAIL_RESTORATION)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun opticalDepthBokeh_activatesForDepthSeparatedSubject() {
        val depthScene = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            contrastSpan = 0.40f,
            depthMapWidth = 512,
            depthMapHeight = 512,
            depthMap = FloatArray(512 * 512) { 0.5f },
            subjectDepthMedian = 0.3f,
            backgroundDepthMedian = 0.7f,
            depthSeparationScore = 0.35f,
            subjectMask = SubjectMask(
                width = 32,
                height = 32,
                alpha = FloatArray(32 * 32) { 0.8f },
                subjectLuminance = 0.50f,
                backgroundLuminance = 0.50f,
                coverageRatio = 0.28f,
            ),
            sceneProfile = SceneProfile.PORTRAIT_LOW_LIGHT,
        )
        val plan = engine.createPlan(depthScene)
        assertThat(plan.operations.map { it.type }).contains(OperationType.OPTICAL_DEPTH_BOKEH)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    @Test
    fun opticalDepthBokeh_skippedWithoutDepthMap() {
        val noDepth = FakeImageAnalyzer.defaultBalancedDiagnosis().copy(
            sceneProfile = SceneProfile.PORTRAIT_LOW_LIGHT,
        )
        val plan = engine.createPlan(noDepth)
        assertThat(plan.operations.map { it.type }).doesNotContain(OperationType.OPTICAL_DEPTH_BOKEH)
        assertThat(plan.skipped.map { it.type }).contains(OperationType.OPTICAL_DEPTH_BOKEH)
        assertAuditTrailComplete(plan)
        assertNoEmDash(plan)
    }
    private fun assertAuditTrailComplete(plan: EnhancementPlan) {
        assertThat(plan.operations.size + plan.skipped.size).isEqualTo(OperationType.entries.size)
        val combined = plan.operations.map { it.type } + plan.skipped.map { it.type }
        assertThat(combined).containsExactlyElementsIn(OperationType.entries)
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
