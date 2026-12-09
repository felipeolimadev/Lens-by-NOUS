package com.nous.camera.core.model

import com.google.common.truth.Truth.assertThat
import com.nous.camera.engine.decision.DecisionEngine
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ProcessingLogFormatterTest {
    @Test
    fun includesInferenceResultPlanQualityAndDurationWithoutSourceUri() {
        val diagnosis = diagnosis().copy(
            adaptivePhotoNetStatus = "completed",
            adaptivePhotoNetDurationMs = 37L,
        )
        val plan = DecisionEngine().createPlan(diagnosis)
        val quality = QualityReport(
            passed = true,
            structuralSimilarity = 0.97f,
            highlightClipDelta = -0.02f,
            skinHueLocked = true,
            recommendedAlpha = 0.8f,
            adjustmentNotes = listOf("Highlights preserved"),
            totalProcessingMs = 143L,
            activeAccelerator = "CPU",
        )

        val log = ProcessingLogFormatter.format(
            diagnosis = diagnosis,
            plan = plan,
            quality = quality,
            routerAccelerator = "ONNX CPU",
            routerDurationMs = 53L,
            executedModels = listOf("AdaptivePhotoNet"),
        )

        assertThat(log).contains("model.adaptive_photo_net.status=completed")
        assertThat(log).contains("model.adaptive_photo_net.duration_ms=37")
        assertThat(log).contains("operation.skipped=")
        assertThat(log).contains("router.models_executed=AdaptivePhotoNet")
        assertThat(log).contains("quality.passed=true")
        assertThat(log).contains("quality.ssim=0.97000")
        assertThat(log).contains("processing.total_ms=143")
        assertThat(log).doesNotContain("content://")
        assertThat(log).doesNotContain("/storage/")
    }

    @Test
    fun recordsModelUnavailableAndFallbackReason() {
        val diagnosis = diagnosis().copy(
            adaptivePhotoNetStatus = "unavailable",
            adaptivePhotoNetFailure = "Falha em /storage/emulated/0/private.onnx",
        )
        val quality = QualityReport(
            passed = true,
            structuralSimilarity = 1f,
            highlightClipDelta = 0f,
            skinHueLocked = false,
            recommendedAlpha = 1f,
            adjustmentNotes = emptyList(),
            totalProcessingMs = 20L,
            activeAccelerator = "CPU",
        )
        val log = ProcessingLogFormatter.format(
            diagnosis,
            DecisionEngine().createPlan(diagnosis),
            quality,
            "CPU",
            5L,
        )

        assertThat(log).contains("model.adaptive_photo_net.status=unavailable")
        assertThat(log).contains("model.adaptive_photo_net.failure=recorded")
        assertThat(log).doesNotContain("/storage/")
        assertThat(log).doesNotContain("private.onnx")
        assertThat(log).contains("router.models_executed=none")
        assertThat(log).contains("model.AdaptivePhotoNet.outcome=fallback:unavailable")
    }

    private fun diagnosis() = ImageDiagnosis(
        width = 1200,
        height = 1600,
        meanLuminance = 0.42f,
        p05Luminance = 0.08f,
        p95Luminance = 0.91f,
        shadowClipRatio = 0.01f,
        highlightClipRatio = 0.03f,
        contrastSpan = 0.83f,
        sharpnessScore = 0.7f,
        noiseEstimate = 0.04f,
        labMeanA = 1f,
        labMeanB = 2f,
        saturationMean = 0.3f,
        faces = emptyList(),
        backgroundLuminance = 0.6f,
        isIntentionalLowKeyNight = false,
        sceneProfile = SceneProfile.OVEREXPOSED,
        analysisDurationMs = 11L,
    )
}
