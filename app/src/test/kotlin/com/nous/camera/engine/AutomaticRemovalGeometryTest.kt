package com.nous.camera.engine

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SubjectMask
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AutomaticRemovalGeometryTest {
    @Test
    fun fullResolutionSourceUsesActualAnalyzerMaskGeometry() {
        val diagnosis = diagnosis().copy(
            width = 16_000,
            height = 10_000,
            subjectMask = SubjectMask(
                width = 512,
                height = 384,
                alpha = FloatArray(512 * 384),
                subjectLuminance = 0.4f,
                backgroundLuminance = 0.6f,
                coverageRatio = 0.3f,
            ),
        )

        assertThat(AutomaticRemovalGeometry.resolveMaskSize(diagnosis, 1440, 1080))
            .isEqualTo(512 to 384)
    }

    @Test
    fun backgroundOnlyMaskUsesAnalyzerProxyScaleFor1440Preview() {
        val diagnosis = diagnosis().copy(
            backgroundMask = FloatArray(512 * 384),
            subjectMask = null,
        )

        assertThat(AutomaticRemovalGeometry.resolveMaskSize(diagnosis, 1440, 1080))
            .isEqualTo(512 to 384)
    }

    @Test
    fun unknownMaskGeometryDisablesCleanupInsteadOfGuessing() {
        val diagnosis = diagnosis().copy(backgroundMask = FloatArray(64))

        assertThat(AutomaticRemovalGeometry.resolveMaskSize(diagnosis, 1440, 1080)).isNull()
    }

    private fun diagnosis() = ImageDiagnosis(
        width = 1440,
        height = 1080,
        meanLuminance = 0.5f,
        p05Luminance = 0.1f,
        p95Luminance = 0.9f,
        shadowClipRatio = 0f,
        highlightClipRatio = 0f,
        contrastSpan = 0.8f,
        sharpnessScore = 0.5f,
        noiseEstimate = 0.01f,
        labMeanA = 0f,
        labMeanB = 0f,
        saturationMean = 0.5f,
        faces = emptyList(),
        backgroundLuminance = 0.5f,
        isIntentionalLowKeyNight = false,
        sceneProfile = SceneProfile.BALANCED,
        analysisDurationMs = 1,
    )
}
