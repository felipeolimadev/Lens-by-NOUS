package com.nous.camera.engine.raw

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class RawBurstBitmapProcessorTest {
    @Test
    fun cameraAwb_usesRGrGbB_order_and_combines_green_channels() {
        val metadata = metadata(colorCorrectionGains = floatArrayOf(2f, 1.4f, 1.0f, 0.5f))

        assertThat(RawBurstProcessingContract.resolveCameraAwb(metadata))
            .isEqualTo(AwbGains(2f, 1.2f, 0.5f))
    }

    @Test
    fun cameraAwb_uses_neutral_gains_when_missing_or_invalid() {
        assertThat(RawBurstProcessingContract.resolveCameraAwb(metadata(colorCorrectionGains = null)))
            .isEqualTo(AwbGains.IDENTITY)
        assertThat(
            RawBurstProcessingContract.resolveCameraAwb(
                metadata(colorCorrectionGains = floatArrayOf(2f, 1f, Float.NaN, 0.5f)),
            ),
        ).isEqualTo(AwbGains.IDENTITY)
    }

    @Test
    fun contract_accepts_sameJpegAnd_matchingGeometry() {
        val payload = payload("content://jpeg/1")

        assertThat(
            RawBurstProcessingContract.isEligible(payload, "content://jpeg/1", 4, 4),
        ).isTrue()
    }

    @Test
    fun contract_rejects_otherJpeg_or_invalidMotion() {
        val payload = payload("content://jpeg/1")
        val invalidMotion = payload.copy(
            frames = payload.frames.map { frame ->
                frame.copy(metadata = frame.metadata.copy(integratedAngularMotionRadians = -1f))
            },
        )

        assertThat(
            RawBurstProcessingContract.isEligible(payload, "content://jpeg/other", 4, 4),
        ).isFalse()
        assertThat(
            RawBurstProcessingContract.isEligible(invalidMotion, "content://jpeg/1", 4, 4),
        ).isFalse()
    }

    @Test
    fun contract_accepts_orientationOnly_aspect_swap() {
        val payload = payload("content://jpeg/portrait", width = 6, height = 4)

        assertThat(
            RawBurstProcessingContract.isEligible(payload, "content://jpeg/portrait", 4, 6),
        ).isTrue()
    }

    @Test
    fun structuralSimilarity_accepts_same_scene_with_exposure_change() {
        val first = scenePattern()
        val exposureChanged = first.map { it * 0.35f }.toFloatArray()

        assertThat(RawBurstProcessingContract.structuralSimilarity(exposureChanged, first, 32, 32))
            .isGreaterThan(0.95f)
    }

    @Test
    fun structuralSimilarity_rejects_scene_change() {
        val first = scenePattern()
        val changed = FloatArray(32 * 32) { index ->
            val x = index % 32
            val y = index / 32
            when {
                x in 4..27 && y in 5..10 -> 1f
                x in 6..12 && y in 20..27 -> 0.5f
                else -> 0.05f
            }
        }

        assertThat(RawBurstProcessingContract.structuralSimilarity(first, changed, 32, 32))
            .isLessThan(0.55f)
    }

    private fun payload(
        uri: String,
        width: Int = 4,
        height: Int = 4,
    ): RawBurstCaptureController.RawCapturePayload =
        RawBurstCaptureController.RawCapturePayload(
            jpegUri = uri,
            frames = (0 until RawBurstCaptureController.MIN_BURST_FRAMES).map { index ->
                RawBurstCaptureController.RawFrame(
                    width = width,
                    height = height,
                    rowStride = width * 2,
                    pixelStride = 2,
                    data = ByteArray(width * height * 2),
                    metadata = metadata(timestampNs = index + 1L),
                )
            },
            cameraId = "camera-0",
            jpegCaptureMetadata = RawBurstCaptureController.JpegCaptureMetadata(
                sensorTimestampNs = 1L,
                exposureTimeNs = 1L,
                sensitivityIso = 100,
            ),
        )

    private fun metadata(
        timestampNs: Long = 1L,
        colorCorrectionGains: FloatArray? = null,
    ): RawBurstCaptureController.RawFrameMetadata =
        RawBurstCaptureController.RawFrameMetadata(
            timestampNs = timestampNs,
            cfa = 0,
            blackLevels = intArrayOf(0, 0, 0, 0),
            whiteLevel = 65_535,
            noiseProfile = null,
            colorCorrectionTransform = null,
            integratedAngularMotionRadians = 0.0001f,
            exposureTimeNs = 1L,
            sensitivityIso = 100,
            colorCorrectionGains = colorCorrectionGains,
        )

    private fun scenePattern(): FloatArray = FloatArray(32 * 32) { index ->
        val x = index % 32
        val y = index / 32
        when {
            x in 4..10 && y in 4..27 -> 1f
            x in 20..27 && y in 8..16 -> 0.5f
            else -> 0.05f
        }
    }
}
