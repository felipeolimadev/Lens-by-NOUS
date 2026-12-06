package com.nous.camera.engine.capture

/**
 * Acquisition choices are deliberately conservative. A RAW plus JPEG capture is one coordinated
 * pair from the same CameraX session, not a burst and not a reason to unbind and bind the camera
 * between frames.
 */
enum class CaptureAcquisitionMode {
    JPEG_ONLY,
    EXPERIMENTAL_RAW_JPEG_PAIR,
}

data class CameraAcquisitionCapabilities(
    val hasJpegOutput: Boolean,
    val hasRawSensorOutput: Boolean,
    /** True only after a device-specific CameraX 1.5.1 pair session has been proven at runtime. */
    val rawJpegPairProven: Boolean,
    val maxRawOutputs: Int,
)

data class CaptureAcquisitionRequest(
    val preferRawJpegPair: Boolean = false,
)

data class CaptureAcquisitionDecision(
    val mode: CaptureAcquisitionMode,
    val reason: String,
    val requiresSessionRebind: Boolean = false,
    val expectedSignalCount: Int = 1,
)

object CoordinatedCapturePolicy {
    fun decide(
        capabilities: CameraAcquisitionCapabilities,
        request: CaptureAcquisitionRequest = CaptureAcquisitionRequest(),
    ): CaptureAcquisitionDecision {
        if (!capabilities.hasJpegOutput) {
            return CaptureAcquisitionDecision(
                mode = CaptureAcquisitionMode.JPEG_ONLY,
                reason = "JPEG output is unavailable on the selected lens.",
            )
        }
        val pairReady = request.preferRawJpegPair &&
            capabilities.hasRawSensorOutput &&
            capabilities.rawJpegPairProven &&
            capabilities.maxRawOutputs >= 1
        return if (pairReady) {
            CaptureAcquisitionDecision(
                mode = CaptureAcquisitionMode.EXPERIMENTAL_RAW_JPEG_PAIR,
                reason = "CameraX pair capability was proven for this lens and session.",
                expectedSignalCount = 2,
            )
        } else {
            CaptureAcquisitionDecision(
                mode = CaptureAcquisitionMode.JPEG_ONLY,
                reason = if (request.preferRawJpegPair) {
                    "RAW plus JPEG pair remains experimental until this lens proves a coordinated session."
                } else {
                    "JPEG is the safe default for a single point-and-shoot capture."
                },
            )
        }
    }

    /** A still capture must not cause a camera rebind. Only a lens or explicit recovery may do so. */
    fun shouldRebindForCapture(previous: CaptureAcquisitionDecision, next: CaptureAcquisitionDecision): Boolean =
        previous.mode != next.mode &&
            previous.mode == CaptureAcquisitionMode.EXPERIMENTAL_RAW_JPEG_PAIR &&
            next.mode == CaptureAcquisitionMode.JPEG_ONLY
}
