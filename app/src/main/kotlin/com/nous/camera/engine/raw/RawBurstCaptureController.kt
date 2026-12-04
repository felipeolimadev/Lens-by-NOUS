package com.nous.camera.engine.raw

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/**
 * Experimental low-level capture API, not connected to the app's CameraX capture/reveal path.
 * It owns an exclusive Camera2 RAW_SENSOR session and must only be called after unbinding
 * CameraX use cases. A caller must explicitly handle the resulting frames and restore camera
 * preview ownership. Device support is queried at runtime; most camera devices do not expose RAW.
 */
class RawBurstCaptureController(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(CameraManager::class.java)
    private val sensors = appContext.getSystemService(SensorManager::class.java)
    private val gyroSamples = GyroscopeWindow(sensors, sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE))

    data class Capability(val cameraId: String, val rawSizes: List<Size>, val maxRawStreams: Int)

    data class RawFrameMetadata(
        val timestampNs: Long,
        val cfa: Int,
        val blackLevels: IntArray,
        val whiteLevel: Int,
        val noiseProfile: FloatArray?,
        val colorCorrectionTransform: FloatArray?,
        val integratedAngularMotionRadians: Float,
        val exposureTimeNs: Long,
        val sensitivityIso: Int,
    )

    data class RawFrame(val width: Int, val height: Int, val rowStride: Int, val pixelStride: Int, val data: ByteArray, val metadata: RawFrameMetadata)

    fun findRawCamera(preferBackCamera: Boolean = true): Capability? {
        for (cameraId in cameraManager.cameraIdList) {
            val characteristics = cameraManager.getCameraCharacteristics(cameraId)
            val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: continue
            if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW !in capabilities) continue
            if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in capabilities) continue
            val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
            if (preferBackCamera && facing != CameraCharacteristics.LENS_FACING_BACK) continue
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
            val sizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
            if (sizes.isNotEmpty()) {
                val maxRawStreams = characteristics.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_RAW) ?: 1
                return Capability(cameraId, sizes, maxRawStreams)
            }
        }
        return null
    }

    /** Captures a six-frame RAW burst by default. Caller must have CAMERA permission and CameraX unbound. */
    suspend fun captureBurst(
        frameCount: Int = DEFAULT_BURST_FRAMES,
        requestedExposureTimeNs: Long = 20_000_000L,
        sensitivityIso: Int = 800,
    ): List<RawFrame> = withContext(Dispatchers.IO) {
        check(ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            "Camera permission is required for RAW burst capture"
        }
        val capability = findRawCamera() ?: error("No back camera advertises RAW_SENSOR and MANUAL_SENSOR")
        require(frameCount in MIN_BURST_FRAMES..MAX_BURST_FRAMES) {
            "Requested RAW frame count must be between $MIN_BURST_FRAMES and $MAX_BURST_FRAMES"
        }
        val characteristics = cameraManager.getCameraCharacteristics(capability.cameraId)
        val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?: error("Camera does not report an exposure range")
        val sensitivityRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            ?: error("Camera does not report a sensitivity range")
        val minExposure = exposureRange.lower
        val maxExposure = exposureRange.upper
        val imageSize = capability.rawSizes
            .filter { it.width.toLong() * it.height <= MAX_RAW_PIXELS }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: error("Camera advertises RAW, but no RAW size fits the ${MAX_RAW_PIXELS / 1_000_000} MP memory limit")
        val reader = ImageReader.newInstance(imageSize.width, imageSize.height, ImageFormat.RAW_SENSOR, frameCount)
        val thread = HandlerThread("NousRawBurst").apply { start() }
        val handler = Handler(thread.looper)
        val cameraDeferred = CompletableDeferred<CameraDevice>()
        val sessionDeferred = CompletableDeferred<CameraCaptureSession>()
        val framesDeferred = CompletableDeferred<List<RawFrame>>()
        val resourcesClosed = AtomicBoolean(false)
        val openedCameraRef = AtomicReference<CameraDevice?>(null)
        val configuredSessionRef = AtomicReference<CameraCaptureSession?>(null)
        val collected = mutableListOf<RawFrame>()
        var retainedBytes = 0L
        val resultsByTimestamp = mutableMapOf<Long, TotalCaptureResult>()
        val imagesByTimestamp = mutableMapOf<Long, Image>()
        val lock = Any()
        fun completeAvailable() {
            if (resourcesClosed.get()) return
            synchronized(lock) {
                if (resourcesClosed.get()) return@synchronized
                val ready = resultsByTimestamp.keys.intersect(imagesByTimestamp.keys).toList()
                for (timestamp in ready) {
                    val image = imagesByTimestamp.remove(timestamp) ?: continue
                    val result = resultsByTimestamp.remove(timestamp)
                    if (result == null) {
                        image.close()
                        continue
                    }
                    val frameBytes = image.planes[0].buffer.remaining().toLong()
                    if (retainedBytes + frameBytes > MAX_RETAINED_RAW_BYTES) {
                        image.close()
                        if (!framesDeferred.isCompleted) {
                            framesDeferred.completeExceptionally(IllegalStateException("RAW burst exceeds the ${MAX_RETAINED_RAW_BYTES / (1024 * 1024)} MiB aggregate memory budget"))
                        }
                        return@synchronized
                    }
                    val exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
                    val frame = image.toFrame(result, characteristics, gyroSamples.integratedMotion(timestamp, timestamp + exposureNs))
                    retainedBytes += frame.data.size
                    collected += frame
                    image.close()
                }
                if (collected.size >= frameCount && !framesDeferred.isCompleted) {
                    framesDeferred.complete(collected.sortedBy { it.metadata.integratedAngularMotionRadians }.take(frameCount))
                }
            }
        }
        reader.setOnImageAvailableListener({ source ->
            val image = source.acquireNextImage() ?: return@setOnImageAvailableListener
            if (resourcesClosed.get()) {
                image.close()
                return@setOnImageAvailableListener
            }
            synchronized(lock) { imagesByTimestamp[image.timestamp] = image }
            completeAvailable()
        }, handler)
        // openCamera is invoked inside try/finally below so synchronous CameraAccessException
        // also releases ImageReader and the dedicated handler thread.

        var camera: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            gyroSamples.start()
            withTimeout(BURST_TIMEOUT_MS) {
                cameraManager.openCamera(capability.cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        openedCameraRef.set(camera)
                        if (resourcesClosed.get() || !cameraDeferred.complete(camera)) {
                            openedCameraRef.compareAndSet(camera, null)
                            camera.close()
                        }
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cameraDeferred.completeExceptionally(IllegalStateException("RAW camera disconnected"))
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cameraDeferred.completeExceptionally(CameraAccessException(error))
                    }
                }, handler)
            val openedCamera = cameraDeferred.await()
            camera = openedCamera
            openedCamera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    configuredSessionRef.set(configured)
                    if (resourcesClosed.get() || !sessionDeferred.complete(configured)) {
                        configuredSessionRef.compareAndSet(configured, null)
                        configured.close()
                    }
                }
                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    failed.close()
                    sessionDeferred.completeExceptionally(IllegalStateException("RAW capture session configuration failed"))
                }
            }, handler)
            val activeSession = sessionDeferred.await()
            session = activeSession
            val exposure = requestedExposureTimeNs.coerceIn(minExposure, maxExposure)
            val iso = sensitivityIso.coerceIn(sensitivityRange.lower, sensitivityRange.upper)
            val requests = (0 until frameCount).map {
                openedCamera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    set(CaptureRequest.SENSOR_EXPOSURE_TIME, gyroSamples.motionLimitedExposure(exposure, minExposure, maxExposure))
                    set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                    set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                }.build()
            }
            activeSession.captureBurst(requests, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    synchronized(lock) { resultsByTimestamp[result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return] = result }
                    completeAvailable()
                }
                override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                    if (!framesDeferred.isCompleted) framesDeferred.completeExceptionally(IllegalStateException("RAW frame capture failed: ${failure.reason}"))
                }
            }, handler)
            framesDeferred.await()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            resourcesClosed.set(true)
            gyroSamples.stop()
            session?.close()
            camera?.close()
            configuredSessionRef.getAndSet(null)?.close()
            openedCameraRef.getAndSet(null)?.close()
            synchronized(lock) { imagesByTimestamp.values.forEach(Image::close); imagesByTimestamp.clear() }
            reader.close()
            thread.quitSafely()
        }
    }

    override fun close() { gyroSamples.close() }

    private fun Image.toFrame(result: TotalCaptureResult, characteristics: CameraCharacteristics, angularMotion: Float): RawFrame {
        val plane = planes[0]
        val bytes = plane.buffer.copyBytes()
        val black = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val blackLevels = IntArray(4) { index -> black?.getOffsetForIndex(index % 2, index / 2) ?: 0 }
        val transform = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { t ->
            FloatArray(9) { i -> t.getElement(i / 3, i % 3).toFloat() }
        }
        val noise = result.get(CaptureResult.SENSOR_NOISE_PROFILE)?.let { pairs -> FloatArray(pairs.size * 2).also { out -> pairs.forEachIndexed { i, pair -> out[i * 2] = pair.first.toFloat(); out[i * 2 + 1] = pair.second.toFloat() } } }
        return RawFrame(width, height, plane.rowStride, plane.pixelStride, bytes, RawFrameMetadata(
            timestampNs = timestamp,
            cfa = characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: -1,
            blackLevels = blackLevels,
            whiteLevel = characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 0,
            noiseProfile = noise,
            colorCorrectionTransform = transform,
            integratedAngularMotionRadians = angularMotion,
            exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
            sensitivityIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
        ))
    }

    private class GyroscopeWindow(
        private val sensorManagerOwner: SensorManager,
        private val sensor: Sensor?,
    ) : SensorEventListener, Closeable {
        private data class Sample(val timestampNs: Long, val x: Double, val y: Double, val z: Double)
        private val mutex = Any()
        private val samples = ArrayDeque<Sample>()
        private var sensorManager: SensorManager? = null
        fun start() = attach(sensorManagerOwner)
        fun attach(manager: SensorManager) {
            if (sensor != null && sensorManager == null) {
                sensorManager = manager
                manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST)
            }
        }
        override fun onSensorChanged(event: SensorEvent) {
            synchronized(mutex) {
                samples.addLast(Sample(event.timestamp, event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble()))
                while (samples.size > MAX_GYRO_SAMPLES) samples.removeFirst()
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        fun motionLimitedExposure(requested: Long, min: Long, max: Long): Long {
            val omega = synchronized(mutex) { samples.lastOrNull()?.let { sqrt(it.x * it.x + it.y * it.y + it.z * it.z) } ?: 0.0 }
            val motionCap = if (omega < 0.02) max else (MAX_ANGULAR_BLUR_RADIANS / omega * 1_000_000_000.0).toLong()
            return requested.coerceAtMost(motionCap).coerceIn(min, max)
        }
        fun integratedMotion(startNs: Long, endNs: Long): Float = synchronized(mutex) {
            val relevant = samples.filter { it.timestampNs in startNs..endNs }
            if (relevant.size < 2) return@synchronized 0f
            var integral = 0.0
            for (index in 1 until relevant.size) {
                val prev = relevant[index - 1]; val current = relevant[index]
                val dt = (current.timestampNs - prev.timestampNs) / 1_000_000_000.0
                val a = sqrt(prev.x * prev.x + prev.y * prev.y + prev.z * prev.z)
                val b = sqrt(current.x * current.x + current.y * current.y + current.z * current.z)
                integral += (a + b) * 0.5 * dt
            }
            integral.toFloat()
        }
        fun stop() { sensorManager?.unregisterListener(this); sensorManager = null }
        override fun close() = stop()
    }

    private fun ByteBuffer.copyBytes(): ByteArray = ByteArray(remaining()).also { get(it) }

    companion object {
        const val MIN_BURST_FRAMES = 6
        const val DEFAULT_BURST_FRAMES = 6
        const val MAX_BURST_FRAMES = 10
        private const val MAX_GYRO_SAMPLES = 512
        private const val MAX_RAW_PIXELS = 4_000_000L
        private const val MAX_RETAINED_RAW_BYTES = 64L * 1024 * 1024
        private const val MAX_ANGULAR_BLUR_RADIANS = 0.003
        private const val BURST_TIMEOUT_MS = 20_000L
    }
}
