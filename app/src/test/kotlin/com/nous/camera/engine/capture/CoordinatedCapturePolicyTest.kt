package com.nous.camera.engine.capture

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class CoordinatedCapturePolicyTest {

    @Test
    fun `jpeg remains default even when raw is advertised`() {
        val decision = CoordinatedCapturePolicy.decide(
            capabilities = CameraAcquisitionCapabilities(
                hasJpegOutput = true,
                hasRawSensorOutput = true,
                rawJpegPairProven = false,
                maxRawOutputs = 1,
            ),
        )

        assertThat(decision.mode).isEqualTo(CaptureAcquisitionMode.JPEG_ONLY)
        assertThat(decision.expectedSignalCount).isEqualTo(1)
        assertThat(decision.requiresSessionRebind).isFalse()
    }

    @Test
    fun `proven pair is two signals and does not require a rebind`() {
        val decision = CoordinatedCapturePolicy.decide(
            capabilities = CameraAcquisitionCapabilities(
                hasJpegOutput = true,
                hasRawSensorOutput = true,
                rawJpegPairProven = true,
                maxRawOutputs = 1,
            ),
            request = CaptureAcquisitionRequest(preferRawJpegPair = true),
        )

        assertThat(decision.mode).isEqualTo(CaptureAcquisitionMode.EXPERIMENTAL_RAW_JPEG_PAIR)
        assertThat(decision.expectedSignalCount).isEqualTo(2)
        assertThat(decision.requiresSessionRebind).isFalse()
    }

    @Test
    fun `missing jpeg always falls back safely`() {
        val decision = CoordinatedCapturePolicy.decide(
            capabilities = CameraAcquisitionCapabilities(
                hasJpegOutput = false,
                hasRawSensorOutput = true,
                rawJpegPairProven = true,
                maxRawOutputs = 1,
            ),
            request = CaptureAcquisitionRequest(preferRawJpegPair = true),
        )

        assertThat(decision.mode).isEqualTo(CaptureAcquisitionMode.JPEG_ONLY)
        assertThat(decision.reason).contains("JPEG")
    }

    @Test
    fun `capture mode transitions do not rebind a live session`() {
        val jpeg = CaptureAcquisitionDecision(
            mode = CaptureAcquisitionMode.JPEG_ONLY,
            reason = "jpeg",
        )
        val pair = CaptureAcquisitionDecision(
            mode = CaptureAcquisitionMode.EXPERIMENTAL_RAW_JPEG_PAIR,
            reason = "pair",
            expectedSignalCount = 2,
        )

        assertThat(CoordinatedCapturePolicy.shouldRebindForCapture(jpeg, pair)).isFalse()
        assertThat(CoordinatedCapturePolicy.shouldRebindForCapture(pair, jpeg)).isTrue()
    }
}
