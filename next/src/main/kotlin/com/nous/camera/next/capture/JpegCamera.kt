package com.nous.camera.next.capture

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import com.nous.camera.next.imaging.BufferLedger
import com.nous.camera.next.imaging.Dimensions
import com.nous.camera.next.imaging.FrameLease
import com.nous.camera.next.imaging.MemoryBudget
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

internal data class PreviewInfo(val size: Size, val sensorOrientation: Int)
internal data class CameraUi(val phase: Phase = Phase.CLOSED, val message: String? = null,
    val saved: Int = 0, val preview: PreviewInfo? = null)

/** One actor per screen, process-wide serial camera executor. Late platform callbacks
 * are handled even after the screen is destroyed. IO has its own bounded worker.
 * F10 is a rear-camera JPEG vertical slice, not RAW or a production camera.
 */
internal class JpegCamera(context: Context, private val guided: GuidedRun? = null, private val publish: (CameraUi) -> Unit) {
    private val app = context.applicationContext
    private val manager = checkNotNull(app.getSystemService(CameraManager::class.java))
    private val machine = SessionMachine(8_000_000_000L)
    private var state = SessionState()
    private var desired: SurfaceTexture? = null
    private var activeTexture: SurfaceTexture? = null
    private var device: CameraDevice? = null
    private var opening = false
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var surface: Surface? = null
    private var characteristics: CameraCharacteristics? = null
    private var selectedPlan: CapabilityPlanner.JpegPlan? = null

    private fun resources(): CapabilityPlanner.Resources {
        val runtime = Runtime.getRuntime()
        val memory = ActivityManager.MemoryInfo()
        checkNotNull(app.getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
        return CapabilityPlanner.Resources(runtime.maxMemory(),runtime.totalMemory()-runtime.freeMemory(),
            memory.availMem,memory.threshold,memory.lowMemory)
    }

    private fun plans(c: CameraCharacteristics, r: CapabilityPlanner.Resources): List<CapabilityPlanner.JpegPlan> {
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        val stills = map.getOutputSizes(ImageFormat.JPEG)?.map { Dimensions(it.width,it.height) }.orEmpty()
        val previews = map.getOutputSizes(SurfaceTexture::class.java)?.map { Dimensions(it.width,it.height) }.orEmpty()
        return CapabilityPlanner.jpegPlans(stills,previews,r)
    }
    private var info: PreviewInfo? = null
    private var rotation = 0
    private var saved = 0
    private var message: String? = null
    @Volatile private var disposed = false
    private var pending: FrameLease<Payload>? = null
    private var resultTimestamp: Long? = null
    private var imageTimestamp: Long? = null
    private var saving = false
    private val completedShots = ArrayDeque<JSONObject>()
    private var shot: JSONObject? = null
    private var shotStartNs: Long = 0
    private var droppedReportRows = 0
    private var guidedStep: String? = null
    private var guidedOrientation: String? = null
    private var lastGuidedPhase: Phase? = null

    fun guidedEvent(name: String, detail: String) = actor.post {
        runCatching { guided?.event(name,detail) }
    }
    fun guidedPreviewSample(frames: Int, elapsedMs: Long) = actor.post {
        val run = guided
        if (run != null && elapsedMs > 0) runCatching {
            run.event("preview_sample","TextureView updates, not sensor FPS",run.metrics()
                .put("updates",frames).put("sample_duration_ms",elapsedMs).put("texture_updates_per_second",frames*1000.0/elapsedMs))
        }
    }

    /** Snapshot on the actor, explicit export only; no image or URI in diagnostics. */
    fun report(callback: (String) -> Unit) = actor.post {
        val memory = ledger.snapshot()
        val data = JSONObject().put("schema", "lens-next-jpeg-probe-v1")
            .put("route", "camera2_oem_jpeg").put("saved_count", saved)
            .put("phase", state.phase.name).put("last_failure", state.failure ?: JSONObject.NULL)
            .put("camera_id", state.cameraId ?: JSONObject.NULL)
            .put("selected_plan", selectedPlan?.let { JSONObject().put("jpeg_width",it.jpeg.width)
                .put("jpeg_height",it.jpeg.height).put("preview_width",it.preview.width)
                .put("preview_height",it.preview.height).put("payload_budget_bytes",it.payloadBudget) } ?: JSONObject.NULL)
            .put("dropped_report_rows", droppedReportRows)
            .put("payload_ledger_process_wide", JSONObject().put("retained_bytes", memory.retainedBytes)
                .put("peak_bytes", memory.peakBytes).put("active", memory.active))
            .put("shots", JSONArray(completedShots.toList())).toString(2)
        main.post { if (!disposed) callback(data) }
    }

    private fun finishShot(status: String) {
        val row = shot ?: return
        shot = null
        row.put("status", status).put("elapsed_ms", (SystemClock.elapsedRealtimeNanos()-shotStartNs)/1_000_000.0)
        if (completedShots.size >= 200) { completedShots.removeFirst(); droppedReportRows++ }
        completedShots.addLast(row)
        val run = guided
        if (run != null) {
            val m = ledger.snapshot()
            row.put("payload_ledger_after",JSONObject().put("retained_bytes",m.retainedBytes)
                .put("peak_bytes",m.peakBytes).put("active",m.active))
            runCatching { run.record(row) }
                .onSuccess { if (status == "saved" && !it) message = "guided_file_invalid" }
                .onFailure { message = "guided_record_failed" }
        }
    }

    private class Payload(val bytes: ByteArray) : AutoCloseable { override fun close() = Unit }

    fun start(texture: SurfaceTexture, displayDegrees: Int) = actor.post {
        if (!disposed) {
            desired = texture
            rotation = displayDegrees
            if (state.phase == Phase.CLOSED && !saving) begin()
            else if (activeTexture !== texture && state.phase != Phase.CLOSING) dispatch(SessionEvent.Close)
        }
    }
    fun stop() = actor.post { desired = null; dispatch(SessionEvent.Close) }
    fun dispose() = actor.post { disposed = true; desired = null; dispatch(SessionEvent.Close) }
    fun shutter(displayDegrees: Int, step: String? = null, orientation: String? = null) = actor.post {
        rotation = displayDegrees
        if (!disposed && desired != null && !saving && state.phase == Phase.PREVIEW) {
            val run = guided
            if (run != null) {
                val rejected = if (step == null) "guided_step_required" else runCatching { run.admission(step) }.getOrElse { "guided_state_error" }
                if (rejected != null) {
                    message = rejected
                    runCatching { run.event("admission_rejected",rejected) }
                    notifyUi()
                    return@post
                }
                val required = GuidedProtocol.steps.firstOrNull { it.id == step }?.orientation
                if (required != null && required != orientation) {
                    message = "guided_orientation_mismatch"
                    notifyUi()
                    return@post
                }
            }
            guidedStep = step
            guidedOrientation = orientation
            dispatch(SessionEvent.Shutter)
        }
    }

    private fun notifyUi() {
        val run = guided
        if (run != null && lastGuidedPhase != state.phase) {
            lastGuidedPhase = state.phase
            runCatching { run.event("camera_phase",state.phase.name) }
        }
        val snapshot = CameraUi(state.phase, message, saved, info)
        main.post { if (!disposed) publish(snapshot) }
    }

    private fun begin() {
        if (desired == null || disposed || saving) return
        try {
            val available = resources()
            val id = manager.cameraIdList.sorted().mapNotNull { id ->
                val c = runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
                    ?: return@mapNotNull null
                if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK)
                    return@mapNotNull null
                val plan = runCatching { plans(c,available).firstOrNull() }.getOrNull()
                    ?: return@mapNotNull null
                id to plan
            }.maxByOrNull { it.second.jpeg.pixels }?.first ?: error("no_admissible_rear_jpeg_plan")
            activeTexture = desired
            message = null
            dispatch(SessionEvent.Open(id))
        } catch (e: Exception) { message = e.javaClass.simpleName; notifyUi() }
    }

    private fun dispatch(event: SessionEvent) {
        val t = machine.reduce(state, event, SystemClock.elapsedRealtimeNanos())
        state = t.state
        notifyUi()
        for (effect in t.effects) {
            try {
                when (effect) {
                    is SessionEffect.OpenDevice -> open(effect)
                    is SessionEffect.Configure -> configure(effect.generation)
                    is SessionEffect.Capture -> capture(effect)
                    is SessionEffect.CloseResources -> closeResources(effect.generation)
                    is SessionEffect.ScheduleTimeout -> {
                        val delay = ((effect.deadlineNs - SystemClock.elapsedRealtimeNanos()).coerceAtLeast(0) / 1_000_000L) + 1
                        actor.postDelayed({
                            dispatch(SessionEvent.Timeout(effect.generation, effect.deadlineNs))
                        }, delay)
                    }
                    is SessionEffect.ReportFailure -> {
                        message = effect.reason
                        shot?.put("session_failure",effect.reason)
                        if (!saving) finishShot(effect.reason)
                        notifyUi()
                    }
                    is SessionEffect.DiscardCallback -> Unit // platform callback owns and closes stale resources
                }
            } catch (e: Exception) {
                actor.post { dispatch(SessionEvent.Error(t.state.generation, e.javaClass.simpleName)) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun open(effect: SessionEffect.OpenDevice) {
        characteristics = manager.getCameraCharacteristics(effect.cameraId)
        opening = true
        try {
            manager.openCamera(effect.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    if (effect.generation != state.generation || state.phase != Phase.OPENING) {
                        camera.close()
                        return
                    }
                    device = camera
                    dispatch(SessionEvent.Opened(effect.generation))
                }
                override fun onDisconnected(camera: CameraDevice) = failed(camera, "disconnected")
                override fun onError(camera: CameraDevice, error: Int) = failed(camera, "camera_error_$error")
                private fun failed(camera: CameraDevice, reason: String) {
                    opening = false
                    if (effect.generation == state.generation) {
                        device = camera
                        dispatch(SessionEvent.Error(effect.generation, reason))
                    }
                    camera.close()
                }
                override fun onClosed(camera: CameraDevice) {
                    if (effect.generation != state.generation) return
                    opening = false
                    device = null
                    if (state.phase == Phase.FAILED) dispatch(SessionEvent.Close)
                    if (state.phase != Phase.CLOSING && state.phase != Phase.CLOSED)
                        dispatch(SessionEvent.Error(effect.generation, "unexpected_close"))
                    completeClose(effect.generation)
                }
            }, actor)
        } catch (e: Exception) { opening = false; throw e }
    }

    @Suppress("DEPRECATION")
    private fun configure(g: Long) {
        val c = checkNotNull(characteristics)
        val plan = plans(c,resources()).firstOrNull() ?: error("no_admissible_stream_plan")
        selectedPlan = plan
        val jpeg = Size(plan.jpeg.width,plan.jpeg.height)
        val preview = Size(plan.preview.width,plan.preview.height)
        val texture = checkNotNull(activeTexture)
        texture.setDefaultBufferSize(preview.width, preview.height)
        val p = Surface(texture).also { surface = it }
        val r = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 2).also { reader = it }
        info = PreviewInfo(preview, checkNotNull(c.get(CameraCharacteristics.SENSOR_ORIENTATION)))
        notifyUi()
        r.setOnImageAvailableListener({ source -> onImage(g, source) }, actor)
        checkNotNull(device).createCaptureSession(listOf(p, r.surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (g != state.generation || state.phase != Phase.CONFIGURING) { s.close(); return }
                session = s
                try {
                    val request = checkNotNull(device).createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    request.addTarget(p)
                    configureAuto(request)
                    s.setRepeatingRequest(request.build(), null, actor)
                    dispatch(SessionEvent.Configured(g))
                } catch (e: Exception) { dispatch(SessionEvent.Error(g, e.javaClass.simpleName)) }
            }
            override fun onConfigureFailed(s: CameraCaptureSession) {
                s.close()
                dispatch(SessionEvent.Error(g,"preview_jpeg_configure_failed"))
            }
        }, actor)
    }

    private fun configureAuto(b: CaptureRequest.Builder) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val af = characteristics?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (af?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true)
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        // Template defaults handle AE/AWB where supported; no manual/flash overrides.
    }

    private fun capture(e: SessionEffect.Capture) {
        clearPending()
        message = null
        shotStartNs = SystemClock.elapsedRealtimeNanos()
        shot = JSONObject().put("generation",e.generation).put("sequence",e.sequence)
            .put("camera_id",state.cameraId).put("jpeg_orientation_degrees",jpegOrientation(checkNotNull(info).sensorOrientation,rotation))
        if (guided != null) {
            shot?.put("attempt_id",java.util.UUID.randomUUID().toString())
                ?.put("guided_step",guidedStep ?: JSONObject.NULL)?.put("ui_orientation",guidedOrientation ?: JSONObject.NULL)
                ?.put("display_rotation_degrees",rotation)?.put("resources_before",guided.metrics())
                ?.put("selected_plan",selectedPlan?.let { JSONObject().put("jpeg_width",it.jpeg.width)
                    .put("jpeg_height",it.jpeg.height).put("preview_width",it.preview.width)
                    .put("preview_height",it.preview.height).put("payload_budget_bytes",it.payloadBudget) } ?: JSONObject.NULL)
        }
        val request = checkNotNull(device).createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        request.addTarget(checkNotNull(reader).surface)
        configureAuto(request)
        request.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation(checkNotNull(info).sensorOrientation, rotation))
        request.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
        checkNotNull(session).capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if (!current(e.generation,e.sequence)) return
                resultTimestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
                shot?.put("result_timestamp_ns",resultTimestamp ?: JSONObject.NULL)
                    ?.put("exposure_ns",result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: JSONObject.NULL)
                    ?.put("iso",result.get(CaptureResult.SENSOR_SENSITIVITY) ?: JSONObject.NULL)
                    ?.put("frame_number",result.frameNumber)
                if (resultTimestamp == null) dispatch(SessionEvent.Error(e.generation,"missing_sensor_timestamp"))
                else match(e.generation,e.sequence)
            }
            override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                if (current(e.generation,e.sequence)) dispatch(SessionEvent.Error(e.generation,"capture_failed"))
            }
        }, actor)
    }

    private fun current(g: Long, seq: Long) = state.generation == g && state.captureSequence == seq &&
        state.phase == Phase.CAPTURING && !saving

    private fun onImage(g: Long, source: ImageReader) {
        try {
            source.acquireNextImage()?.use { image ->
                val seq = state.captureSequence
                if (!current(g,seq) || source !== reader || pending != null) return
                val buffer = image.planes.single().buffer
                val bytes = buffer.remaining()
                val currentBudget = minOf(checkNotNull(selectedPlan).payloadBudget,resources().payloadBudget)
                check(bytes > 0 && bytes.toLong() <= currentBudget &&
                    ledger.snapshot().retainedBytes <= currentBudget - bytes.toLong()) { "jpeg_dynamic_budget_exceeded" }
                val lease = ledger.allocate(bytes.toLong(),"jpeg-camera") {
                    Payload(ByteArray(bytes).also { buffer.get(it) })
                } ?: error("jpeg_budget_exceeded")
                pending = lease
                imageTimestamp = image.timestamp
                shot?.put("image_timestamp_ns",image.timestamp)?.put("jpeg_bytes",bytes)
                    ?.put("image_width",image.width)?.put("image_height",image.height)
                match(g,seq)
            }
        } catch (e: Exception) {
            if (g == state.generation && state.phase == Phase.CAPTURING)
                dispatch(SessionEvent.Error(g,e.javaClass.simpleName))
        } catch (_: OutOfMemoryError) {
            if (g == state.generation && state.phase == Phase.CAPTURING)
                dispatch(SessionEvent.Error(g,"jpeg_allocation_failed"))
        }
    }

    private fun match(g: Long, seq: Long) {
        val held = pending ?: return
        val result = resultTimestamp ?: return
        if (result != imageTimestamp) {
            dispatch(SessionEvent.Error(g,"jpeg_timestamp_mismatch"))
            return
        }
        val lease = held.transfer("jpeg-store")
        pending = null
        saving = true
        shot?.put("timestamp_match",true)
        val attempt = shot?.optString("attempt_id")
        val evidence = shot?.let { JSONObject(it.toString()) }
        io.execute {
            val ok = try {
                lease.borrow { payload ->
                    if (guided == null) JpegStore.save(app,payload.bytes)
                    else guided.save(checkNotNull(attempt),payload.bytes,checkNotNull(evidence))
                }
                true
            } catch (_: Exception) { false } finally { lease.close() }
            actor.post {
                saving = false
                if (ok) saved++
                message = if (ok) "jpeg_saved" else "jpeg_save_failed"
                finishShot(if (ok) "saved" else "save_failed")
                if (g == state.generation && state.phase == Phase.CAPTURING && state.captureSequence == seq) {
                    if (ok) dispatch(SessionEvent.CaptureFinished(g,seq))
                    else dispatch(SessionEvent.Error(g,"jpeg_save_failed"))
                } else { notifyUi(); if (state.phase == Phase.CLOSED && desired != null) begin() }
            }
        }
    }

    private fun clearPending() {
        pending?.close()
        pending = null
        resultTimestamp = null
        imageTimestamp = null
    }

    private fun closeResources(g: Long) {
        clearPending()
        if (!saving && state.failure == null) finishShot("cancelled")
        runCatching { session?.close() }; session = null
        runCatching { reader?.close() }; reader = null
        runCatching { surface?.release() }; surface = null
        info = null
        val d = device
        if (d != null) d.close()
        else if (!opening) actor.post { completeClose(g) }
    }

    private fun completeClose(g: Long) {
        if (state.generation != g || state.phase != Phase.CLOSING) return
        activeTexture = null
        dispatch(SessionEvent.Closed(g))
        // Never loop on HAL error; a fresh user action/lifecycle restart is required.
        if (state.failure == null && desired != null && !disposed && !saving) begin()
    }

    companion object {
        private val actor = Handler(HandlerThread("lens-next-camera").apply { start() }.looper)
        private val main = Handler(Looper.getMainLooper())
        private val io = Executors.newSingleThreadExecutor()
        private val ledger = BufferLedger(MemoryBudget(CapabilityPlanner.MAX_JPEG_PAYLOAD))
        // Back camera only. Display rotation is relative to natural orientation.
        internal fun jpegOrientation(sensor: Int, display: Int): Int = (sensor - display + 360) % 360
    }
}
