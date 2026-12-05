package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import com.nous.camera.engine.raw.AwbGains
import com.nous.camera.engine.raw.LinearRgbFrame
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class OnnxNeuralAwbRunnerTest {
    @Test
    fun preprocessing_keepsLinearCornerSamplesAndWritesNchw() {
        val frame = LinearRgbFrame(
            width = 2,
            height = 2,
            pixels = floatArrayOf(
                0.1f, 0.2f, 0.3f,
                0.4f, 0.5f, 0.6f,
                0.7f, 0.8f, 0.9f,
                1.0f, 0.0f, 0.25f,
            ),
        )
        val output = FloatArray(3 * 256 * 256)

        Fc4Preprocessing.writeLinearNchw(frame, output)

        val plane = 256 * 256
        assertThat(output[0]).isWithin(0.00001f).of(0.1f)
        assertThat(output[255]).isWithin(0.00001f).of(0.4f)
        assertThat(output[plane]).isWithin(0.00001f).of(0.2f)
        assertThat(output[2 * plane + 255]).isWithin(0.00001f).of(0.6f)
        assertThat(output[plane - 1]).isWithin(0.00001f).of(1.0f)
    }

    @Test
    fun preprocessing_clampsLinearProxyToExportRangeWithoutApplyingGammaHere() {
        val frame = LinearRgbFrame(
            width = 1,
            height = 1,
            pixels = floatArrayOf(-0.25f, 0.5f, 1.75f),
        )
        val output = FloatArray(3 * 256 * 256)

        Fc4Preprocessing.writeLinearNchw(frame, output)

        val plane = 256 * 256
        assertThat(output[0]).isEqualTo(0f)
        assertThat(output[plane]).isEqualTo(0.5f)
        assertThat(output[2 * plane]).isEqualTo(1f)
    }

    @Test
    fun gains_areInverseIlluminantNormalizedByGreenWithEpsilonProtection() {
        assertThat(Fc4AwbMath.gainsFromIlluminant(floatArrayOf(0.5f, 1f, 2f)))
            .isEqualTo(AwbGains(2f, 1f, 0.5f))

        val protected = Fc4AwbMath.gainsFromIlluminant(floatArrayOf(0f, 0f, 0f))
        assertThat(protected).isEqualTo(AwbGains.IDENTITY)
        assertThat(Fc4AwbMath.gainsFromIlluminant(floatArrayOf(Float.NaN, 1f, 1f))).isNull()
        assertThat(Fc4AwbMath.gainsFromIlluminant(floatArrayOf(-0.1f, 1f, 1f))).isNull()
    }

    @Test
    fun missingModel_fallsBackWithoutOpeningOrt() = runBlocking {
        val runner = OnnxNeuralAwbRunner(resolveModelPath = { null })
        val cameraAwb = AwbGains(1.2f, 1f, 0.8f)

        val result = runner.estimateGains(
            LinearRgbFrame(1, 1, floatArrayOf(0.2f, 0.3f, 0.4f)),
            cameraAwb = cameraAwb,
        )

        assertThat(result).isEqualTo(cameraAwb)
        runner.invalidateLoadedModel()
        runner.close()
        runner.invalidateLoadedModel()
    }
}
