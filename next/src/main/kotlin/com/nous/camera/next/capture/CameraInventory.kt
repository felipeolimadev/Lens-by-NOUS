package com.nous.camera.next.capture

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as K
import android.hardware.camera2.CameraManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** Read-only Camera2 capability discovery. Advertisement is not a tested stream combination.
 * Run off the main thread. No camera opened, no capture, no serial/GPS/account data.
 */
internal object CameraInventory {
    fun read(context: Context): String {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: error("Camera service unavailable")
        val ids = manager.cameraIdList.sorted()
        val rows = JSONArray()
        val physical = mutableSetOf<String>()
        fun camera(id: String, standalone: Boolean): JSONObject {
            val row = JSONObject().put("camera_id", id).put("standalone_advertised", standalone)
            try {
                val c = manager.getCameraCharacteristics(id)
                fun <T> key(k: K.Key<T>): T? = c.get(k)
                fun put(name: String, value: Any?) { row.put(name, value ?: JSONObject.NULL) }
                val members = c.physicalCameraIds.sorted()
                physical.addAll(members)
                val caps = key(K.REQUEST_AVAILABLE_CAPABILITIES)
                val raw = caps?.contains(K.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                put("physical_ids", JSONArray(members))
                put("hardware_level_code", key(K.INFO_SUPPORTED_HARDWARE_LEVEL))
                put("lens_facing_code", key(K.LENS_FACING))
                put("sensor_orientation_degrees", key(K.SENSOR_ORIENTATION))
                put("timestamp_source_code", key(K.SENSOR_INFO_TIMESTAMP_SOURCE))
                put("cfa_code", key(K.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT))
                put("white_level", key(K.SENSOR_INFO_WHITE_LEVEL))
                put("pixel_array", key(K.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { JSONArray(listOf(it.width, it.height)) })
                put("active_array", key(K.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { JSONArray(listOf(it.left,it.top,it.right,it.bottom)) })
                put("focal_lengths_mm", key(K.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.let { JSONArray(it.toList()) })
                put("exposure_range_ns", key(K.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { JSONArray(listOf(it.lower,it.upper)) })
                put("iso_range", key(K.SENSOR_INFO_SENSITIVITY_RANGE)?.let { JSONArray(listOf(it.lower,it.upper)) })
                put("ae_lock", key(K.CONTROL_AE_LOCK_AVAILABLE))
                put("awb_lock", key(K.CONTROL_AWB_LOCK_AVAILABLE))
                put("af_modes", key(K.CONTROL_AF_AVAILABLE_MODES)?.let { JSONArray(it.toList()) })
                put("capabilities", caps?.let { JSONArray(it.toList()) })
                put("raw_capability", when (raw) { true -> "advertised"; false -> "not_advertised"; null -> "unknown" })
                put("max_raw_outputs", key(K.REQUEST_MAX_NUM_OUTPUT_RAW))
                put("max_processed_outputs", key(K.REQUEST_MAX_NUM_OUTPUT_PROC))
                put("max_stalling_outputs", key(K.REQUEST_MAX_NUM_OUTPUT_PROC_STALLING))
                put("noise_profile_result_key", c.availableCaptureResultKeys?.any { it.name == "android.sensor.noiseProfile" })
                val map = key(K.SCALER_STREAM_CONFIGURATION_MAP)
                val streams = JSONArray()
                for ((name, format) in listOf("RAW16" to ImageFormat.RAW_SENSOR, "RAW10" to ImageFormat.RAW10,
                    "RAW12" to ImageFormat.RAW12, "JPEG" to ImageFormat.JPEG, "YUV420" to ImageFormat.YUV_420_888)) {
                    val sizes = if (map != null && format in map.outputFormats) map.getOutputSizes(format) else null
                    val list = JSONArray()
                    sizes?.sortedByDescending { it.width.toLong()*it.height }?.forEach { size ->
                        list.put(JSONObject().put("width",size.width).put("height",size.height)
                            .put("min_frame_ns",map?.getOutputMinFrameDuration(format,size) ?: JSONObject.NULL)
                            .put("stall_ns",map?.getOutputStallDuration(format,size) ?: JSONObject.NULL))
                    }
                    streams.put(JSONObject().put("format",name).put("status",when {
                        map == null -> "unknown"; sizes.isNullOrEmpty() -> "not_advertised"; else -> "advertised"
                    }).put("sizes",list))
                }
                put("streams", streams)
                put("preview_sizes", map?.getOutputSizes(SurfaceTexture::class.java)?.let { sizes ->
                    JSONArray(sizes.map { JSONObject().put("width", it.width).put("height", it.height) })
                })
                put("session_test_status", "not_tested")
                put("status", "read")
            } catch (e: Exception) {
                row.put("status", "failed").put("error_type", e.javaClass.simpleName)
            }
            return row
        }
        ids.forEach { rows.put(camera(it,true)) }
        // Only physical IDs discovered from the public API. These may not be independently openable.
        (physical - ids.toSet()).sorted().forEach { rows.put(camera(it,false)) }
        return JSONObject().put("schema", "lens-next-camera-inventory-v1")
            .put("sdk",Build.VERSION.SDK_INT).put("manufacturer",Build.MANUFACTURER)
            .put("model",Build.MODEL).put("camera_count",ids.size)
            .put("heap_max_bytes",Runtime.getRuntime().maxMemory())
            .put("capture_tested",false).put("cameras",rows).toString(2)
    }
}
