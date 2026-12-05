package com.nous.camera.engine.raw

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.SceneProfile
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class RawCaptureSupportTest {

    @Test
    fun `missing or incompatible capability selects JPEG fallback`() {
        assertThat(RawCaptureSupport.shouldAttempt(capability = null, frameCount = 6)).isFalse()
        assertThat(
            RawCaptureSupport.shouldAttempt(
                rawSizes = listOf(RawCaptureSupport.RawSize(4000, 3000)),
                maxRawStreams = 1,
                frameCount = 6,
            ),
        ).isFalse()
    }

    @Test
    fun `usable even raw geometry and stream capacity enables optional path`() {
        val rawSizes = listOf(RawCaptureSupport.RawSize(2000, 2000))
        assertThat(
            RawCaptureSupport.shouldAttempt(
                rawSizes = rawSizes,
                maxRawStreams = 1,
                frameCount = 6,
            ),
        ).isTrue()
        assertThat(
            RawCaptureSupport.shouldAttempt(
                rawSizes = rawSizes,
                maxRawStreams = 1,
                frameCount = 5,
            ),
        ).isFalse()
    }

    @Test
    fun `raw burst is limited to scenes that benefit from multi-frame capture`() {
        assertThat(RawCaptureSupport.isSceneEligible(SceneProfile.BALANCED)).isFalse()
        assertThat(RawCaptureSupport.isSceneEligible(SceneProfile.LOW_LIGHT)).isTrue()
        assertThat(RawCaptureSupport.isSceneEligible(SceneProfile.BACKLIT_PORTRAIT)).isTrue()
    }

    @Test
    fun `jpeg to raw timestamps must be ordered and stay inside handoff window`() {
        val jpegTimestampNs = 10_000_000_000L

        assertThat(
            RawCaptureSupport.isTemporalPairAcceptable(
                jpegTimestampNs = jpegTimestampNs,
                rawTimestampsNs = listOf(10_020_000_000L, 10_900_000_000L),
            ),
        ).isTrue()
        assertThat(
            RawCaptureSupport.isTemporalPairAcceptable(
                jpegTimestampNs = jpegTimestampNs,
                rawTimestampsNs = listOf(9_999_000_000L, 10_100_000_000L),
            ),
        ).isFalse()
        assertThat(
            RawCaptureSupport.isTemporalPairAcceptable(
                jpegTimestampNs = jpegTimestampNs,
                rawTimestampsNs = listOf(10_020_000_000L, 12_001_000_000L),
            ),
        ).isFalse()
    }

    @Test
    fun `raw option requires positive scene exposure metadata`() {
        assertThat(
            RawCaptureSupport.isValidJpegCaptureMetadata(
                RawBurstCaptureController.JpegCaptureMetadata(
                    sensorTimestampNs = 1L,
                    exposureTimeNs = 20_000_000L,
                    sensitivityIso = 800,
                ),
            ),
        ).isTrue()
        assertThat(
            RawCaptureSupport.isValidJpegCaptureMetadata(
                RawBurstCaptureController.JpegCaptureMetadata(
                    sensorTimestampNs = 1L,
                    exposureTimeNs = 0L,
                    sensitivityIso = 800,
                ),
            ),
        ).isFalse()
    }

    @Test
    fun `awb gains keep R Gr Gb B order and expose neutral fallback`() {
        val metadata = RawBurstCaptureController.RawFrameMetadata(
            timestampNs = 1L,
            cfa = 0,
            blackLevels = intArrayOf(0, 0, 0, 0),
            whiteLevel = 65_535,
            noiseProfile = null,
            colorCorrectionTransform = null,
            integratedAngularMotionRadians = 0f,
            exposureTimeNs = 1L,
            sensitivityIso = 100,
            colorCorrectionGains = floatArrayOf(2f, 1.1f, 1.2f, 1.8f),
        )
        assertThat(metadata.effectiveColorCorrectionGains.toList())
            .containsExactly(2f, 1.1f, 1.2f, 1.8f)
            .inOrder()

        val absent = metadata.copy(colorCorrectionGains = null)
        assertThat(absent.effectiveColorCorrectionGains.toList())
            .containsExactly(1f, 1f, 1f, 1f)
            .inOrder()
    }

    @Test
    fun `payload store rejects aggregate payloads over its cap`() {
        val store = RawCapturePayloadStore(maxRetainedBytes = 4)
        val payload = RawBurstCaptureController.RawCapturePayload(
            jpegUri = "content://jpeg/1",
            frames = listOf(
                RawBurstCaptureController.RawFrame(
                    width = 2,
                    height = 2,
                    rowStride = 4,
                    pixelStride = 2,
                    data = ByteArray(8),
                    metadata = RawBurstCaptureController.RawFrameMetadata(
                        timestampNs = 1L,
                        cfa = 0,
                        blackLevels = intArrayOf(0, 0, 0, 0),
                        whiteLevel = 65_535,
                        noiseProfile = null,
                        colorCorrectionTransform = null,
                        integratedAngularMotionRadians = 0f,
                        exposureTimeNs = 1L,
                        sensitivityIso = 100,
                    ),
                ),
            ),
        )

        assertThat(store.put(payload)).isFalse()
        assertThat(store.take(payload.jpegUri)).isNull()
    }
}
