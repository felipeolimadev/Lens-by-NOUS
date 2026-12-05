package com.nous.camera.engine.raw

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Memory-bounded Bayer-domain merge for Camera2 RAW_SENSOR buffers.
 *
 * The native path performs coarse-to-fine geometric alignment with quarter-pixel refinement,
 * tile-local motion rejection, and frequency-domain Wiener fusion with a Hann window. It stops
 * at planar Bayer by design. Demosaic, camera AWB/CCM, and exposure fusion remain explicit Kotlin
 * stages so camera metadata and the Kotlin fallback stay available when native processing fails.
 */
class HdrPlusBurstMerger {
    private val nativeAvailable = runCatching { System.loadLibrary("nous_hdrplus") }.isSuccess

    data class RawFrameBuffer(
        val width: Int,
        val height: Int,
        val rowStride: Int,
        val pixelStride: Int,
        val data: ByteArray,
        val cfaArrangement: Int,
        val blackLevels: IntArray,
        val whiteLevel: Int,
        val integratedAngularMotionRadians: Float,
    )

    /** Bayer samples in planar [R, G1, G2, B] order, normalized to unsigned 16-bit range. */
    data class LinearRawFrame(
        val width: Int,
        val height: Int,
        val cfaArrangement: Int,
        val samples: ShortArray,
    ) {
        init {
            require(samples.size == width * height)
        }

        fun unsignedSample(plane: Int, x: Int, y: Int): Int {
            require(plane in 0..3 && x in 0 until width / 2 && y in 0 until height / 2)
            val planeSize = (width / 2) * (height / 2)
            return samples[plane * planeSize + y * (width / 2) + x].toInt() and 0xffff
        }
    }

    fun mergeCaptured(frames: List<RawBurstCaptureController.RawFrame>): LinearRawFrame = merge(
        frames.map { frame ->
            RawFrameBuffer(
                width = frame.width,
                height = frame.height,
                rowStride = frame.rowStride,
                pixelStride = frame.pixelStride,
                data = frame.data,
                cfaArrangement = frame.metadata.cfa,
                blackLevels = frame.metadata.blackLevels,
                whiteLevel = frame.metadata.whiteLevel,
                integratedAngularMotionRadians = frame.metadata.integratedAngularMotionRadians,
            )
        },
    )

    /** Stable post-merge boundary for the capture owner, independent of CameraX. */
    fun mergeToLinearRgb(
        frames: List<RawBurstCaptureController.RawFrame>,
        awb: AwbGains = AwbGains.IDENTITY,
        ccm: ColorCorrectionMatrix = ColorCorrectionMatrix.IDENTITY,
    ): LinearRgbFrame = LinearRgbFrame.fromLinearRaw(mergeCaptured(frames)).applyAwbAndCcm(awb, ccm)

    fun mergeToExposureFusedRgb(
        frames: List<RawBurstCaptureController.RawFrame>,
        awb: AwbGains = AwbGains.IDENTITY,
        ccm: ColorCorrectionMatrix = ColorCorrectionMatrix.IDENTITY,
    ): LinearRgbFrame = LaplacianExposureFusion.fuse(mergeToLinearRgb(frames, awb, ccm))

    /**
     * Merge a short RAW burst. A temporal outlier is treated as motion and replaced with the
     * corresponding anchor sample. Frames must have matching sensor geometry and CFA layout.
     */
    fun merge(frames: List<RawFrameBuffer>): LinearRawFrame {
        require(frames.size >= MIN_FRAMES) { "At least $MIN_FRAMES RAW frames are required" }
        val anchor = frames.minBy { it.integratedAngularMotionRadians }
        validateBurst(frames, anchor)

        val planeWidth = anchor.width / 2
        val planeHeight = anchor.height / 2
        val planeSize = planeWidth * planeHeight
        val merged = ShortArray(anchor.width * anchor.height)
        val values = IntArray(frames.size)
        val ordered = frames.sortedBy { it.integratedAngularMotionRadians }
        if (nativeAvailable && ordered.size <= MAX_NATIVE_FRAMES && ordered.all {
                it.rowStride == anchor.rowStride && it.pixelStride == anchor.pixelStride
            }
        ) {
            val nativeSamples = nativeMerge(
                anchor.width,
                anchor.height,
                anchor.rowStride,
                anchor.pixelStride,
                anchor.cfaArrangement,
                anchor.blackLevels,
                anchor.whiteLevel,
                ordered.map { it.data }.toTypedArray(),
                IntArray(ordered.size) { it },
            )
            if (nativeSamples != null) {
                return LinearRawFrame(anchor.width, anchor.height, anchor.cfaArrangement, nativeSamples)
            }
        }
        val anchorIndex = ordered.indexOf(anchor)
        val whiteRange = anchor.whiteLevel - anchor.blackLevels.minOrNull()!!
        val motionThreshold = max(32, whiteRange / 32)

        for (plane in 0..3) {
            val (rowOffset, columnOffset) = cfaPosition(anchor.cfaArrangement, plane)
            for (y in 0 until planeHeight) {
                val sensorRow = y * 2 + rowOffset
                for (x in 0 until planeWidth) {
                    val sensorColumn = x * 2 + columnOffset
                    for (frameIndex in ordered.indices) {
                        val frame = ordered[frameIndex]
                        val raw = readU16(frame, sensorRow, sensorColumn)
                        val black = frame.blackLevels[sensorRow % 2 * 2 + sensorColumn % 2]
                        values[frameIndex] = ((raw - black).coerceAtLeast(0) * 65535L / (frame.whiteLevel - black).coerceAtLeast(1)).toInt()
                    }
                    values.sort()
                    val median = values[values.size / 2]
                    val anchorValue = readNormalized(ordered[anchorIndex], sensorRow, sensorColumn)
                    val span = values.last() - values.first()
                    val selected = if (span > motionThreshold) anchorValue else median
                    merged[plane * planeSize + y * planeWidth + x] = selected.coerceIn(0, 65535).toShort()
                }
            }
        }
        return LinearRawFrame(anchor.width, anchor.height, anchor.cfaArrangement, merged)
    }

    private fun validateBurst(frames: List<RawFrameBuffer>, anchor: RawFrameBuffer) {
        require(anchor.width > 1 && anchor.height > 1 && anchor.width % 2 == 0 && anchor.height % 2 == 0)
        require(anchor.whiteLevel > 0 && anchor.blackLevels.size == 4)
        frames.forEach { frame ->
            require(frame.width == anchor.width && frame.height == anchor.height)
            require(frame.cfaArrangement == anchor.cfaArrangement)
            require(frame.whiteLevel == anchor.whiteLevel && frame.blackLevels.contentEquals(anchor.blackLevels))
            require(frame.pixelStride >= 2 && frame.rowStride >= frame.width * frame.pixelStride)
            val lastSampleEnd = (frame.height - 1) * frame.rowStride +
                (frame.width - 1) * frame.pixelStride + 2
            require(frame.data.size >= lastSampleEnd)
        }
    }

    private fun readU16(frame: RawFrameBuffer, row: Int, column: Int): Int {
        val offset = row * frame.rowStride + column * frame.pixelStride
        return (frame.data[offset].toInt() and 0xff) or ((frame.data[offset + 1].toInt() and 0xff) shl 8)
    }

    private fun readNormalized(frame: RawFrameBuffer, row: Int, column: Int): Int {
        val black = frame.blackLevels[row % 2 * 2 + column % 2]
        return ((readU16(frame, row, column) - black).coerceAtLeast(0) * 65535L /
            (frame.whiteLevel - black).coerceAtLeast(1)).toInt()
    }

    private fun cfaPosition(cfa: Int, plane: Int): Pair<Int, Int> {
        // Android CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT values.
        val positions = when (cfa) {
            0 -> arrayOf(0 to 0, 0 to 1, 1 to 0, 1 to 1) // RGGB
            1 -> arrayOf(0 to 1, 0 to 0, 1 to 1, 1 to 0) // GRBG
            2 -> arrayOf(1 to 0, 1 to 1, 0 to 0, 0 to 1) // GBRG
            3 -> arrayOf(1 to 1, 1 to 0, 0 to 1, 0 to 0) // BGGR
            else -> throw IllegalArgumentException("Unsupported CFA arrangement: $cfa")
        }
        return positions[plane]
    }

    private external fun nativeMerge(
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        cfa: Int,
        blackLevels: IntArray,
        whiteLevel: Int,
        frames: Array<ByteArray>,
        frameOrder: IntArray,
    ): ShortArray?

    companion object {
        const val MIN_FRAMES = 3
        private const val MAX_NATIVE_FRAMES = 10
    }
}
