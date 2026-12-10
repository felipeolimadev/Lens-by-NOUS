package com.nous.camera.feature.settings

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.nous.camera.core.model.EnhancementResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Bounded local history of successful reveals; never stores pictures, URIs or raw EXIF strings. */
internal class DeviceDiagnosticHistory(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("lens_diagnostic_history_v1", Context.MODE_PRIVATE)
    suspend fun record(source: Uri, imported: Boolean, result: EnhancementResult,
        raw: com.nous.camera.engine.raw.RawBurstCaptureController.RawCapturePayload? = null,
    ) = withContext(Dispatchers.IO) {
        val d = result.diagnosis
        val q = result.qualityReport
        val row = JSONObject().apply {
            put("pipeline_revision", com.nous.camera.core.model.PhotonicPipeline.REVISION)
            put("source", if (imported) "import" else "camera")
            put("width", result.nativeOriginal.width); put("height", result.nativeOriginal.height)
            put("scene", d.sceneProfile.name)
            put("faces", d.faces.size)
            put("face_detector", d.faceDetectionStatus.name)
            put("raw_merge_used", d.hasRawBurst)
            put("night", d.isNightScene)
            put("mean_luminance", d.meanLuminance.toDouble())
            put("p05", d.p05Luminance.toDouble()); put("p95", d.p95Luminance.toDouble())
            put("noise", d.noiseEstimate.toDouble())
            put("sharpness", d.sharpnessScore.toDouble())
            put("analysis_ms", d.analysisDurationMs)
            put("adaptive_status", d.adaptivePhotoNetStatus)
            put("adaptive_ms", d.adaptivePhotoNetDurationMs)
            put("processing_ms", q.totalProcessingMs)
            put("accelerator", q.activeAccelerator)
            put("quality_passed", q.passed)
            put("ssim", q.structuralSimilarity.toDouble())
            put("highlight_clip_delta", q.highlightClipDelta.toDouble())
            put("safety_alpha", q.recommendedAlpha.toDouble())
            q.outputMeanRgbDelta?.let { put("output_mean_rgb_delta", it.toDouble()) }
            put("operations", JSONArray().apply {
                result.plan.operations.forEach { op -> put(JSONObject().apply {
                    put("operation", op.type.name)
                    put("strength", op.strength.toDouble())
                    put("outcome", q.operationOutcomes[op.type] ?: "not_reported")
                }) }
            })
            put("raw_capture", JSONObject().apply {
                put("payload_present", raw != null)
                if (raw != null) {
                    put("camera_id", raw.cameraId)
                    put("frame_count", raw.frames.size)
                    put("retained_bytes", raw.retainedBytes)
                    put("jpeg_exif_orientation", raw.jpegExifOrientation)
                    put("sensor_orientation_degrees", raw.sensorOrientationDegrees)
                    raw.jpegCaptureMetadata?.let {
                        put("jpeg_iso", it.sensitivityIso); put("jpeg_exposure_ns", it.exposureTimeNs)
                        put("flash_fired", it.flashFired)
                    }
                    put("frames", JSONArray().apply {
                        raw.frames.take(12).forEach { frame ->
                            val m = frame.metadata
                            put(JSONObject().apply {
                                put("width", frame.width); put("height", frame.height)
                                put("row_stride", frame.rowStride); put("pixel_stride", frame.pixelStride)
                                put("iso", m.sensitivityIso); put("exposure_ns", m.exposureTimeNs)
                                if (m.integratedAngularMotionRadians.isFinite()) put("motion_rad", m.integratedAngularMotionRadians.toDouble())
                                put("cfa", m.cfa); put("white_level", m.whiteLevel)
                                put("black_levels", JSONArray(m.blackLevels.toList()))
                                m.noiseProfile?.let { put("noise_profile", JSONArray(it.filter(Float::isFinite))) }
                                m.colorCorrectionTransform?.let { put("ccm", JSONArray(it.filter(Float::isFinite))) }
                                m.colorCorrectionGains?.let { put("awb_gains", JSONArray(it.filter(Float::isFinite))) }
                                raw.jpegCaptureMetadata?.let { put("delta_from_jpeg_ns", m.timestampNs - it.sensorTimestampNs) }
                            })
                        }
                    })
                }
            })
            put("capture_exif", runCatching {
                app.contentResolver.openInputStream(source)?.use { stream ->
                    val exif = ExifInterface(stream)
                    JSONObject().apply {
                        put("orientation", exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
                        put("iso", exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, -1))
                        for ((key, tag) in listOf("exposure_seconds" to ExifInterface.TAG_EXPOSURE_TIME,
                            "aperture" to ExifInterface.TAG_F_NUMBER, "focal_length_mm" to ExifInterface.TAG_FOCAL_LENGTH)) {
                            val value = exif.getAttributeDouble(tag, -1.0)
                            if (value.isFinite() && value >= 0) put(key, value)
                        }
                    }
                } ?: JSONObject().put("status", "unavailable")
            }.getOrElse { JSONObject().put("status", "unavailable") })
        }
        synchronized(prefs) {
            val previous = snapshot()
            val updated = JSONArray().put(row)
            for (i in 0 until minOf(previous.length(), 11)) updated.put(previous.getJSONObject(i))
            prefs.edit().putString("runs", updated.toString()).apply()
        }
        row
    }
    fun snapshot(): JSONArray = runCatching { JSONArray(prefs.getString("runs", "[]") ?: "[]") }
        .getOrElse { JSONArray() }
    fun clear() { synchronized(prefs) { prefs.edit().remove("runs").apply() } }
}
