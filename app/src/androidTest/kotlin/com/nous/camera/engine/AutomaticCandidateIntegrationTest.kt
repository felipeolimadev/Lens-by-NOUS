package com.nous.camera.engine

import android.graphics.Bitmap
import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.QualityReport
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.QualityValidationOutput
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.core.model.pipeline.RouterOutput
import com.nous.camera.engine.decision.DecisionEngine
import com.nous.camera.engine.generative.AutomaticDistractionRemoval
import com.nous.camera.engine.generative.MiganInpainter
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class AutomaticCandidateIntegrationTest {
    @Test
    fun balancedFrameSelectsCleanupOnlyInsideApprovedMask() = runBlocking {
        val scene = balancedScene()
        val bitmap = sceneBitmap()
        val inpaintCalls = intArrayOf(0)
        val removal = AutomaticDistractionRemoval(MiganInpainter { crop, keepMask, side ->
            inpaintCalls[0]++
            fillWithKeptMean(crop, keepMask, side)
        })
        val orchestrator = orchestrator(scene, removal)

        val result = orchestrator.enhanceAutomatically(bitmap, bitmap)

        assertThat(result.usedCandidate).isTrue()
        assertThat(result.selectionReason).contains("limpeza")
        assertThat(inpaintCalls[0]).isEqualTo(1)
        assertThat(result.selectedBitmap).isNotSameInstanceAs(bitmap)
        assertThat(pixel(result.selectedBitmap, 30, 30)).isEqualTo(pixel(bitmap, 30, 30))
        assertThat(pixel(result.selectedBitmap, 370, 195)).isNotEqualTo(pixel(bitmap, 370, 195))
        result.enhancement.enhancedPreview.recycle()
        if (result.selectedBitmap !== bitmap) result.selectedBitmap.recycle()
        bitmap.recycle()
    }

    @Test
    fun faceOverlapVetoesCleanupBeforeInference() = runBlocking {
        val scene = balancedScene().copy(
            faces = listOf(FaceRegion(NormalizedRect(0.66f, 0.40f, 0.80f, 0.62f), 0.61f, 120f, 80f)),
        )
        val bitmap = sceneBitmap()
        val inpaintCalls = intArrayOf(0)
        val removal = AutomaticDistractionRemoval(MiganInpainter { crop, keepMask, side ->
            inpaintCalls[0]++
            fillWithKeptMean(crop, keepMask, side)
        })
        val orchestrator = orchestrator(scene, removal)

        val result = orchestrator.enhanceAutomatically(bitmap, bitmap)

        assertThat(result.usedCandidate).isFalse()
        assertThat(inpaintCalls[0]).isEqualTo(0)
        assertThat(result.selectionReason).contains("JPEG preservado")
        result.enhancement.enhancedPreview.recycle()
        if (result.selectedBitmap !== bitmap) result.selectedBitmap.recycle()
        bitmap.recycle()
    }

    private fun orchestrator(diagnosis: ImageDiagnosis, removal: AutomaticDistractionRemoval) =
        DefaultPhotoEnhancementOrchestrator(
            imageAnalyzer = FakeAnalyzer(diagnosis),
            decisionEngine = DecisionEngine(),
            enhancementRouter = FakeRouter(),
            qualityValidator = PassingValidator(),
            distractionRemoval = removal,
        )

    private class FakeAnalyzer(private val diagnosis: ImageDiagnosis) : ImageAnalyzer {
        override suspend fun analyze(bitmap: Bitmap) = diagnosis.copy(width = bitmap.width, height = bitmap.height)
        override fun analyzeLiveFrame(lumaBytes: ByteArray, width: Int, height: Int, rotationDegrees: Int) =
            LiveSceneHint(SceneProfile.BALANCED, "balanced", 0.62f, false, 0f)
    }

    private class FakeRouter : EnhancementRouter {
        override suspend fun process(
            nativeBitmap: Bitmap,
            diagnosis: ImageDiagnosis,
            plan: com.nous.camera.core.model.EnhancementPlan,
        ) = RouterOutput(nativeBitmap.copy(Bitmap.Config.ARGB_8888, false), "CPU fixture", 1L)

        override fun supportedOperations() = OperationType.entries.toSet()
    }

    private class PassingValidator : QualityValidator {
        override suspend fun validate(
            originalBitmap: Bitmap,
            candidateBitmap: Bitmap,
            diagnosis: ImageDiagnosis,
            plan: com.nous.camera.core.model.EnhancementPlan,
            activeAccelerator: String,
            totalProcessingMs: Long,
            applyRecommendedAlpha: Boolean,
        ) = QualityValidationOutput(
            validatedBitmap = candidateBitmap,
            report = QualityReport(
                passed = true,
                structuralSimilarity = 1f,
                highlightClipDelta = 0f,
                skinHueLocked = false,
                recommendedAlpha = 1f,
                adjustmentNotes = emptyList(),
                totalProcessingMs = totalProcessingMs,
                activeAccelerator = activeAccelerator,
            ),
        )
    }

    private fun balancedScene() = ImageDiagnosis(
        width = 512,
        height = 384,
        meanLuminance = 0.62f,
        p05Luminance = 0.55f,
        p95Luminance = 0.68f,
        shadowClipRatio = 0f,
        highlightClipRatio = 0f,
        contrastSpan = 0.70f,
        sharpnessScore = 0.08f,
        noiseEstimate = 0.003f,
        labMeanA = 0f,
        labMeanB = 0f,
        saturationMean = 0.35f,
        faces = emptyList(),
        backgroundLuminance = 0.62f,
        isIntentionalLowKeyNight = false,
        sceneProfile = SceneProfile.BALANCED,
        analysisDurationMs = 1L,
        backgroundMask = FloatArray(512 * 384) { 1f },
    )

    private fun sceneBitmap(): Bitmap {
        val width = 512
        val height = 384
        val pixels = IntArray(width * height) { gray(160) }
        for (y in 176..215) for (x in 352..391) pixels[y * width + x] = 0xffff2020.toInt()
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun fillWithKeptMean(crop: ByteArray, keepMask: ByteArray, side: Int): ByteArray {
        val sums = LongArray(3)
        var count = 0
        for (pixel in 0 until side * side) if (keepMask[pixel].toInt() != 0) {
            for (channel in 0..2) sums[channel] += crop[pixel * 3 + channel].toInt() and 0xff
            count++
        }
        val mean = ByteArray(3) { channel -> (sums[channel] / count.coerceAtLeast(1)).toByte() }
        return ByteArray(crop.size) { index -> mean[index % 3] }
    }

    private fun pixel(bitmap: Bitmap, x: Int, y: Int) = bitmap.getPixel(x, y)
    private fun gray(channel: Int) = (0xff shl 24) or (channel shl 16) or (channel shl 8) or channel
}
