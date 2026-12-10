package com.nous.camera.next.imaging

/** Pure JVM contracts. All times are nanoseconds, storage quantities are bytes. */
enum class TimestampSource { REALTIME, UNKNOWN }
enum class Cfa { RGGB, GRBG, GBRG, BGGR, UNKNOWN }
enum class PixelFormat { RAW16, JPEG, YUV420 }
enum class Support { UNKNOWN, ADVERTISED, TESTED, FAILED }

data class Dimensions(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }
    val pixels: Long get() = width.toLong() * height
}

data class Crop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init { require(left >= 0 && top >= 0 && right > left && bottom > top) }
    fun inside(size: Dimensions): Boolean = right <= size.width && bottom <= size.height
}

/** RAW16 only for the initial contract; no unverified RAW10/12 packing support. */
data class Raw16Layout(
    val size: Dimensions,
    val rowStrideBytes: Int,
    val pixelStrideBytes: Int,
    val bufferBytes: Long,
) {
    init {
        require(pixelStrideBytes == 2)
        require(rowStrideBytes > 0 && bufferBytes > 0)
        require(rowStrideBytes.toLong() >= size.width.toLong() * pixelStrideBytes)
        require(bufferBytes >= minimumReadableBytes)
    }
    // Last row may lack trailing row padding. No full-stride allocation assumption.
    val minimumReadableBytes: Long
        get() = (size.height - 1L) * rowStrideBytes + size.width.toLong() * pixelStrideBytes
}

data class FrameMetadata(
    val cameraId: String,
    val generation: Long,
    val sensorTimestampNs: Long,
    val timestampSource: TimestampSource,
    val frameNumber: Long?,
    val exposureTimeNs: Long?,
    val sensitivityIso: Int?,
    val cfa: Cfa,
    val sensorOrientationDegrees: Int,
    val crop: Crop?,
    val whiteLevel: Int?,
) {
    init {
        require(cameraId.isNotBlank() && generation >= 0 && sensorTimestampNs > 0)
        require(frameNumber == null || frameNumber >= 0)
        require(exposureTimeNs == null || exposureTimeNs > 0)
        require(sensitivityIso == null || sensitivityIso > 0)
        require(sensorOrientationDegrees in setOf(0, 90, 180, 270))
        require(whiteLevel == null || whiteLevel > 0)
    }
    // Unknown metadata stays unknown. A raw development stage must add its own
    // stronger black-level, color, shading and exposure validation before use.
    fun hasBasicRawMetadata(): Boolean =
        cfa != Cfa.UNKNOWN && exposureTimeNs != null && sensitivityIso != null && whiteLevel != null
}

data class StreamSpec(val format: PixelFormat, val size: Dimensions, val support: Support)

data class CaptureIntent(
    val cameraId: String,
    val generation: Long,
    val shutterElapsedNs: Long,
    val maxCaptureDurationNs: Long,
    val maxRetainedBytes: Long,
    val requestedFormat: PixelFormat,
) {
    init {
        require(cameraId.isNotBlank() && generation >= 0 && shutterElapsedNs >= 0)
        require(maxCaptureDurationNs > 0 && maxRetainedBytes > 0)
    }
}

sealed interface CaptureOutcome {
    data class Saved(val uri: String, val format: PixelFormat, val fallbackReason: String?) : CaptureOutcome {
        init { require(uri.isNotBlank()) }
    }
    data class Failed(val reason: String, val recoverable: Boolean) : CaptureOutcome {
        init { require(reason.isNotBlank()) }
    }
}

/** Admission arithmetic uses subtraction to prevent overflow. */
data class MemoryBudget(val maxBytes: Long) {
    init { require(maxBytes > 0) }
    fun admits(retainedBytes: Long, requestedBytes: Long): Boolean =
        retainedBytes in 0..maxBytes && requestedBytes > 0 && requestedBytes <= maxBytes - retainedBytes
}
