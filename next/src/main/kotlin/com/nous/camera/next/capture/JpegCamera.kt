package com.nous.camera.next.capture

import android.annotation.SuppressLint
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
import com.nous.camera.next.imaging.FrameLease
import com.nous.camera.next.imaging.MemoryBudget
import java.util.concurrent.Executors
import kotlin.math.abs

internal data class PreviewInfo(val size: Size, val sensorOrientation: Int)
internal data class CameraUi(val phase: Phase = Phase.CLOSED, val message: String? = null,
    val saved: Int = 0, val preview: PreviewInfo? = null)

/** One actor per screen, process-wide serial camera executor. Late platform callbacks
 * are handled even after the screen is destroyed. IO has its own bounded worker.
 * F10 is a rear-camera JPEG vertical slice, not RAW or a production camera.
 */
internal class JpegCamera(context: Context, private val publish: (CameraUi) -> Unit) {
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
    private var info: PreviewInfo? = null
    private var rotation = 0
    private var saved = 0
    private var message: String? = null
    @Volatile private var disposed = false
    private var pending: FrameLease<Payload>? = null
    private var resultTimestamp: Long? = null
    private var imageTimestamp: Long? = null
    private var saving = false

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
    fun shutter(displayDegrees: Int) = actor.post {
        rotation = displayDegrees
        if (!disposed && desired != null && !saving) dispatch(SessionEvent.Shutter)
    }

    private fun notifyUi() {
        val snapshot = CameraUi(state.phase, message, saved, info)
        main.post { if (!disposed) publish(snapshot) }
    }

    private fun begin() {
        if (desired == null || disposed || saving) return
        try {
            val id = manager.cameraIdList.firstOrNull {
                val c = manager.getCameraCharacteristics(it)
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                    c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.JPEG)?.isNotEmpty() == true
            } ?: error("no_rear_jpeg_camera")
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
                    is SessionEffect.ReportFailure -> { message = effect.reason; notifyUi() }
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
        val map = checkNotNull(c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
        // Cap initial JPEG size to 16 MP; no RAW admission assumption. Prefer matching preview aspect.
        val jpeg = checkNotNull(map.getOutputSizes(ImageFormat.JPEG)).filter { it.width.toLong()*it.height <= 16_000_000L }
            .maxByOrNull { it.width.toLong()*it.height } ?: error("no_bounded_jpeg_size")
        val preview = checkNotNull(map.getOutputSizes(SurfaceTexture::class.java))
            .filter { it.width.toLong()*it.height <= 2_100_000L }
            .minWithOrNull(compareBy<Size> { abs(it.width.toDouble()/it.height - jpeg.width.toDouble()/jpeg.height) }
                .thenByDescending { it.width.toLong()*it.height }) ?: error("no_bounded_preview")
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
        val request = checkNotNull(device).createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        request.addTarget(checkNotNull(reader).surface)
        configureAuto(request)
        request.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation(checkNotNull(info).sensorOrientation, rotation))
        request.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
        checkNotNull(session).capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if (!current(e.generation,e.sequence)) return
                resultTimestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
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
                val lease = ledger.allocate(bytes.toLong(),"jpeg-camera") {
                    Payload(ByteArray(bytes).also { buffer.get(it) })
                } ?: error("jpeg_budget_exceeded")
                pending = lease
                imageTimestamp = image.timestamp
                match(g,seq)
            }
        } catch (e: Exception) {
            if (g == state.generation && state.phase == Phase.CAPTURING)
                dispatch(SessionEvent.Error(g,e.javaClass.simpleName))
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
        io.execute {
            val ok = try {
                lease.borrow { JpegStore.save(app,it.bytes) }
                true
            } catch (_: Exception) { false } finally { lease.close() }
            actor.post {
                saving = false
                if (ok) saved++
                message = if (ok) "jpeg_saved" else "jpeg_save_failed"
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
        private val ledger = BufferLedger(MemoryBudget(32L*1024*1024))
        // Back camera only. Display rotation is relative to natural orientation.
        internal fun jpegOrientation(sensor: Int, display: Int): Int = (sensor - display + 360) % 360
    }
}
