package com.nous.camera.feature.settings

import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.StatFs
import com.nous.camera.BuildConfig
import com.nous.camera.core.model.HardwareTelemetry
import com.nous.camera.core.model.ModelInstallState
import com.nous.camera.core.model.NeuralModelItemState
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Allowlisted technical information only. No photos, paths, serials, Android ID, GPS or logs from other apps. */
internal object DeviceDiagnosticsCollector {
    suspend fun collect(
        context: Context,
        models: List<NeuralModelItemState>,
        telemetry: HardwareTelemetry,
        extensionProbe: suspend () -> JSONObject,
        benchmark: (suspend () -> JSONObject)?,
        history: () -> JSONArray = { JSONArray() },
    ): String = withContext(Dispatchers.IO) {
        val root = JSONObject()
        root.put("schema_version", 2)
        root.put("pipeline_revision", com.nous.camera.core.model.PhotonicPipeline.REVISION)
        root.put("app_version", BuildConfig.VERSION_NAME)
        root.put("app_version_code", BuildConfig.VERSION_CODE)
        root.put("device", JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("device", Build.DEVICE)
            put("product", Build.PRODUCT)
            put("hardware", Build.HARDWARE)
            put("board", Build.BOARD)
            put("android_release", Build.VERSION.RELEASE)
            put("sdk", Build.VERSION.SDK_INT)
            put("security_patch", Build.VERSION.SECURITY_PATCH)
            put("abis", array(Build.SUPPORTED_ABIS.asList()))
            put("cpu_cores_available", Runtime.getRuntime().availableProcessors())
            if (Build.VERSION.SDK_INT >= 31) {
                put("soc_manufacturer", Build.SOC_MANUFACTURER)
                put("soc_model", Build.SOC_MODEL)
            }
        })
        root.put("resources_before", resources(context))
        root.put("graphics", attempt { graphics(context) })
        root.put("camera2", attempt { cameras(context) })
        root.put("camerax_extensions", suspendAttempt { extensionProbe() })
        root.put("sensors", attempt {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            JSONObject().apply {
                for ((label, type) in listOf("gyro" to Sensor.TYPE_GYROSCOPE,
                    "accelerometer" to Sensor.TYPE_ACCELEROMETER,
                    "light" to Sensor.TYPE_LIGHT, "rotation_vector" to Sensor.TYPE_ROTATION_VECTOR)) {
                    val sensor = sm.getDefaultSensor(type)
                    put(label, if (sensor == null) JSONObject.NULL else JSONObject().apply {
                        put("name", sensor.name); put("vendor", sensor.vendor)
                        put("resolution", sensor.resolution.toDouble()); put("min_delay_us", sensor.minDelay)
                    })
                }
            }
        })
        root.put("model_inventory", JSONArray().apply {
            models.forEach { item ->
                put(JSONObject().apply {
                    put("id", item.spec.id.name)
                    put("format", item.spec.format.name)
                    put("expected_bytes", item.spec.sizeBytes)
                    put("catalog_sha256", item.spec.sha256)
                    put("artifact_verified_in_catalog", item.spec.sizeBytes > 0 && item.spec.sha256.length == 64 && item.spec.sha256.any { it != '0' })
                    put("bundled_only", item.spec.bundledOnly)
                    put("state", when (item.state) {
                        is ModelInstallState.Installed -> "installed"
                        is ModelInstallState.Downloading -> "downloading"
                        is ModelInstallState.Failed -> "failed"
                        ModelInstallState.NotInstalled -> "not_installed"
                    })
                    (item.state as? ModelInstallState.Installed)?.let { put("installed_bytes", it.sizeBytes) }
                    put("bundled_asset_present", runCatching {
                        context.assets.list("models")?.contains(item.spec.fileName) == true
                    }.getOrDefault(false))
                })
            }
        })
        root.put("last_real_photo_run", JSONObject().apply {
            put("accelerator", telemetry.activeAccelerator ?: JSONObject.NULL)
            put("processing_ms", telemetry.lastProcessingMs ?: JSONObject.NULL)
        })
        val recent = history()
        root.put("recent_reveals", recent)
        root.put("recent_reveals_status", if (recent.length() == 0) "no_recorded_reveals" else "available")
        root.put("benchmarks", if (benchmark == null) JSONObject().put("status", "not_requested")
            else suspendAttempt { benchmark() })
        root.put("resources_after", resources(context))
        root.put("limitations", array(listOf(
            "Reported capabilities do not prove a successful camera session.",
            "Synthetic tests do not measure real photographic quality or full-resolution peak memory.",
            "No actual camera frames or personal data are collected."
        )))
        root.toString(2)
    }

    private fun resources(context: Context): JSONObject {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return JSONObject().apply {
            put("total_ram_bytes", mem.totalMem)
            put("available_ram_bytes", mem.availMem)
            put("low_memory", mem.lowMemory)
            put("memory_class_mb", am.memoryClass)
            put("large_memory_class_mb", am.largeMemoryClass)
            put("java_heap_max_bytes", Runtime.getRuntime().maxMemory())
            put("java_heap_used_bytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
            put("native_heap_allocated_bytes", Debug.getNativeHeapAllocatedSize())
            put("process_pss_kb", Debug.getPss())
            put("storage_available_bytes", StatFs(context.filesDir.absolutePath).availableBytes)
            put("power_save", power.isPowerSaveMode)
            if (Build.VERSION.SDK_INT >= 29) put("thermal_status", power.currentThermalStatus)
        }
    }

    private fun cameras(context: Context): JSONObject {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = manager.cameraIdList
        return JSONObject().apply {
            put("status", "enumerated")
            put("cameras", JSONArray().apply {
                for (id in ids) put(attempt {
                    val c = manager.getCameraCharacteristics(id)
                    val caps = c.get(C.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                    JSONObject().apply {
                        put("camera_id", id)
                        put("lens_facing", c.get(C.LENS_FACING))
                        put("hardware_level", c.get(C.INFO_SUPPORTED_HARDWARE_LEVEL))
                        put("sensor_orientation", c.get(C.SENSOR_ORIENTATION))
                        put("capability_codes", array(caps.toList()))
                        put("raw", caps.contains(C.REQUEST_AVAILABLE_CAPABILITIES_RAW))
                        put("burst", caps.contains(C.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE))
                        put("manual_sensor", caps.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR))
                        put("manual_post", caps.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING))
                        put("sensor_pixel_array", c.get(C.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.toString())
                        put("active_array", c.get(C.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.toShortString())
                        put("physical_size_mm", c.get(C.SENSOR_INFO_PHYSICAL_SIZE)?.toString())
                        put("cfa", c.get(C.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT))
                        put("white_level", c.get(C.SENSOR_INFO_WHITE_LEVEL))
                        put("iso_range", c.get(C.SENSOR_INFO_SENSITIVITY_RANGE)?.toString())
                        put("exposure_ns_range", c.get(C.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.toString())
                        put("max_frame_duration_ns", c.get(C.SENSOR_INFO_MAX_FRAME_DURATION))
                        put("focal_lengths_mm", array(c.get(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()))
                        put("apertures", array(c.get(C.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty()))
                        put("ois_modes", array(c.get(C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList().orEmpty()))
                        put("video_stabilization_modes", array(c.get(C.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList().orEmpty()))
                        put("ae_modes", array(c.get(C.CONTROL_AE_AVAILABLE_MODES)?.toList().orEmpty()))
                        put("ae_compensation_range", c.get(C.CONTROL_AE_COMPENSATION_RANGE)?.toString())
                        put("ae_compensation_step", c.get(C.CONTROL_AE_COMPENSATION_STEP)?.toString())
                        put("ae_fps_ranges", array(c.get(C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { it.toString() }.orEmpty()))
                        put("af_modes", array(c.get(C.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty()))
                        put("awb_modes", array(c.get(C.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty()))
                        put("scene_modes", array(c.get(C.CONTROL_AVAILABLE_SCENE_MODES)?.toList().orEmpty()))
                        put("noise_reduction_modes", array(c.get(C.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toList().orEmpty()))
                        put("edge_modes", array(c.get(C.EDGE_AVAILABLE_EDGE_MODES)?.toList().orEmpty()))
                        put("tonemap_modes", array(c.get(C.TONEMAP_AVAILABLE_TONE_MAP_MODES)?.toList().orEmpty()))
                        put("max_digital_zoom", c.get(C.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)?.toDouble())
                        put("flash", c.get(C.FLASH_INFO_AVAILABLE))
                        val streams = c.get(C.SCALER_STREAM_CONFIGURATION_MAP)
                        val formats = linkedMapOf("jpeg" to ImageFormat.JPEG, "raw_sensor" to ImageFormat.RAW_SENSOR,
                            "raw10" to ImageFormat.RAW10, "raw12" to ImageFormat.RAW12,
                            "yuv420" to ImageFormat.YUV_420_888)
                        if (Build.VERSION.SDK_INT >= 34) formats["jpeg_r"] = ImageFormat.JPEG_R
                        val rawSizes = streams?.takeIf { ImageFormat.RAW_SENSOR in it.outputFormats }?.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty()
                        val eligibleRaw = rawSizes.filter { com.nous.camera.engine.raw.RawCaptureSupport.isUsableDimensions(it.width, it.height) }
                        put("lens_raw_policy", JSONObject().apply {
                            put("eligible_sizes", array(eligibleRaw.map { it.toString() }))
                            put("minimum_frames", com.nous.camera.engine.raw.RawBurstCaptureController.MIN_BURST_FRAMES)
                            put("status", when {
                                rawSizes.isEmpty() -> "no_raw_stream"
                                eligibleRaw.isEmpty() -> "blocked_by_current_size_budget"
                                else -> "size_eligible_not_capture_validated"
                            })
                            put("minimum_burst_bytes_by_size", JSONObject().apply {
                                for (size in rawSizes) put(size.toString(), size.width.toLong() * size.height * 2 * com.nous.camera.engine.raw.RawBurstCaptureController.MIN_BURST_FRAMES)
                            })
                        })
                        put("streams", JSONObject().apply {
                            for ((name, format) in formats) {
                                put(name, JSONArray().apply {
                                    streams?.takeIf { format in it.outputFormats }?.getOutputSizes(format)?.sortedByDescending { it.width.toLong() * it.height }?.forEach { size ->
                                        put(JSONObject().apply {
                                            put("w", size.width); put("h", size.height)
                                            put("min_frame_ns", runCatching { streams?.getOutputMinFrameDuration(format, size) }.getOrNull())
                                            put("stall_ns", runCatching { streams?.getOutputStallDuration(format, size) }.getOrNull())
                                        })
                                    }
                                })
                            }
                        })
                        if (Build.VERSION.SDK_INT >= 28) put("physical_camera_ids", array(c.physicalCameraIds.sorted()))
                        if (Build.VERSION.SDK_INT >= 30) put("zoom_ratio_range", c.get(C.CONTROL_ZOOM_RATIO_RANGE)?.toString())
                        if (Build.VERSION.SDK_INT >= 31) {
                            put("camera2_extensions", attempt {
                                val ext = manager.getCameraExtensionCharacteristics(id)
                                JSONObject().apply {
                                    put("supported_codes", array(ext.supportedExtensions))
                                    put("jpeg_sizes_by_extension", JSONObject().apply {
                                        for (mode in ext.supportedExtensions) {
                                            put(mode.toString(), array(runCatching {
                                                ext.getExtensionSupportedSizes(mode, ImageFormat.JPEG).map { it.toString() }
                                            }.getOrDefault(emptyList())))
                                        }
                                    })
                                }
                            })
                        }
                        if (Build.VERSION.SDK_INT >= 33) {
                            put("dynamic_range_profiles", array(c.get(C.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles?.sorted().orEmpty()))
                        }
                    }
                })
            })
        }
    }

    private fun graphics(context: Context): JSONObject {
        val pm = context.packageManager
        val out = JSONObject()
        out.put("vulkan_features", JSONArray().apply {
            pm.systemAvailableFeatures.filter { it.name?.startsWith("android.hardware.vulkan") == true }.forEach {
                put(JSONObject().put("name", it.name).put("version", it.version))
            }
        })
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1))
        var glContext = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val attrs = intArrayOf(EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0)
            val config = requireNotNull(configs[0])
            glContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(glContext != EGL14.EGL_NO_CONTEXT)
            surface = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE)
            check(EGL14.eglMakeCurrent(display, surface, surface, glContext))
            out.put("status", "queried")
            out.put("egl_version", EGL14.eglQueryString(display, EGL14.EGL_VERSION))
            out.put("gl_vendor", GLES20.glGetString(GLES20.GL_VENDOR))
            out.put("gl_renderer", GLES20.glGetString(GLES20.GL_RENDERER))
            out.put("gl_version", GLES20.glGetString(GLES20.GL_VERSION))
            out.put("glsl_version", GLES20.glGetString(GLES20.GL_SHADING_LANGUAGE_VERSION))
            out.put("gl_extensions", GLES20.glGetString(GLES20.GL_EXTENSIONS))
            val max = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0)
            out.put("max_texture_size", max[0])
        } catch (error: Exception) {
            out.put("status", "failed")
            out.put("error_type", error.javaClass.simpleName)
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (glContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, glContext)
            // Do not terminate the process-shared EGL display used by Compose/CameraX.
            EGL14.eglReleaseThread()
        }
        return out
    }

    private fun array(values: Iterable<*>): JSONArray = JSONArray().apply { values.forEach { put(it) } }
    private inline fun attempt(block: () -> JSONObject): JSONObject = try { block() }
    catch (c: CancellationException) { throw c }
    catch (e: Exception) { JSONObject().put("status", "failed").put("error_type", e.javaClass.simpleName) }
    private suspend fun suspendAttempt(block: suspend () -> JSONObject): JSONObject = try { block() }
    catch (c: CancellationException) { throw c }
    catch (e: Exception) { JSONObject().put("status", "failed").put("error_type", e.javaClass.simpleName) }
}
