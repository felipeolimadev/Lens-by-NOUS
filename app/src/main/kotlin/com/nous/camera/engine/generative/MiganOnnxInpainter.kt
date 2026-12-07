package com.nous.camera.engine.generative

import android.content.Context
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

/** CPU-only MI-GAN adapter. Session creation and every inference are confined to one thread. */
class MiganOnnxInpainter(
    context: Context,
    private val inferenceTimeoutMillis: Long = DEFAULT_INFERENCE_TIMEOUT_MILLIS,
) : MiganInpainter, AutoCloseable {
    init { require(inferenceTimeoutMillis > 0L) }
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nous-migan-cpu").apply { isDaemon = true }
    }
    private val env = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null
    private val ownerThread = AtomicReference<Thread?>(null)
    private val inferenceInFlight = AtomicBoolean(false)
    @Volatile private var closed = false

    override fun inpaint(cropRgb: ByteArray, keepMask: ByteArray, side: Int): ByteArray? {
        if (closed || side != AutomaticDistractionRemoval.MIGAN_SIDE ||
            cropRgb.size != side * side * CHANNELS || keepMask.size != side * side
        ) return null
        return runOnOwner {
            val active = session ?: createSession() ?: return@runOnOwner null
            try {
                val pixels = ByteBuffer.allocateDirect(cropRgb.size).order(ByteOrder.nativeOrder())
                    .put(MiganTensorLayout.toChw(cropRgb, side)).apply { rewind() }
                val mask = ByteBuffer.allocateDirect(keepMask.size).order(ByteOrder.nativeOrder()).put(keepMask).apply { rewind() }
                OnnxTensor.createTensor(env, pixels, IMAGE_SHAPE, OnnxJavaType.UINT8).use { imageTensor ->
                    OnnxTensor.createTensor(env, mask, MASK_SHAPE, OnnxJavaType.UINT8).use { maskTensor ->
                        active.run(mapOf(IMAGE_INPUT to imageTensor, MASK_INPUT to maskTensor), setOf(OUTPUT)).use { result ->
                            val value = result.get(OUTPUT) as? OnnxTensor ?: return@use null
                            val output = value.byteBuffer.order(ByteOrder.nativeOrder())
                            if (output.remaining() != cropRgb.size) return@use null
                            val planar = ByteArray(output.remaining()).also(output::get)
                            MiganTensorLayout.toHwc(planar, side)
                        }
                    }
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun createSession(): OrtSession? = try {
        val path = verifiedModelFile()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            env.createSession(path.absolutePath, options).also { loaded ->
                if (!hasExpectedContract(loaded)) {
                    loaded.close()
                    return null
                }
                session = loaded
            }
        }
    } catch (_: Throwable) {
        null
    }

    private fun hasExpectedContract(active: OrtSession): Boolean {
        if (active.inputNames != setOf(IMAGE_INPUT, MASK_INPUT) || active.outputNames != setOf(OUTPUT)) return false
        fun valid(name: String, dims: LongArray): Boolean {
            val info = active.inputInfo[name]?.info as? TensorInfo ?: return false
            return info.type == OnnxJavaType.UINT8 && info.shape.contentEquals(dims)
        }
        val outputInfo = active.outputInfo[OUTPUT]?.info as? TensorInfo ?: return false
        return valid(IMAGE_INPUT, IMAGE_SHAPE) && valid(MASK_INPUT, MASK_SHAPE) &&
            outputInfo.type == OnnxJavaType.UINT8 && outputInfo.shape.contentEquals(IMAGE_SHAPE)
    }

    private fun verifiedModelFile(): File {
        val target = File(appContext.filesDir, MODEL_FILE)
        if (!target.exists() || !target.isFile || sha256(target) != MODEL_SHA256) {
            appContext.assets.open(ASSET_PATH).use { input -> target.outputStream().use(input::copyTo) }
        }
        check(sha256(target) == MODEL_SHA256) { "MI-GAN model checksum mismatch" }
        return target
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.inputStream().use { input -> input.readBytes() })
        .joinToString("") { "%02x".format(it) }

    private fun runOnOwner(block: () -> ByteArray?): ByteArray? {
        if (!inferenceInFlight.compareAndSet(false, true)) return null
        if (ownerThread.get() === Thread.currentThread()) {
            return try { block() } finally { inferenceInFlight.set(false) }
        }
        val future: Future<ByteArray?> = try { executor.submit<ByteArray?> {
            ownerThread.compareAndSet(null, Thread.currentThread())
            try { block() } finally { inferenceInFlight.set(false) }
        } } catch (_: Throwable) {
            inferenceInFlight.set(false)
            return null
        }
        return try {
            future.get(inferenceTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // Do not interrupt native inference: ORT still owns the tensors and session. The result
            // is discarded and a queued retry is allowed to proceed after the current run ends.
            future.cancel(false)
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(false)
            null
        } catch (_: Throwable) {
            null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { executor.execute { session?.close(); session = null } }
        executor.shutdown()
    }

    companion object {
        private const val CHANNELS = 3
        const val DEFAULT_INFERENCE_TIMEOUT_MILLIS = 8_000L
        private const val ASSET_PATH = "models/migan/migan_pipeline_v2.onnx"
        private const val MODEL_FILE = "migan_pipeline_v2.onnx"
        const val MODEL_SHA256 = "6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b"
        const val IMAGE_INPUT = "image"
        const val MASK_INPUT = "mask"
        const val OUTPUT = "result"
        private val IMAGE_SHAPE = longArrayOf(1, 3, 512, 512)
        private val MASK_SHAPE = longArrayOf(1, 1, 512, 512)
    }
}

internal object MiganTensorLayout {
    private const val CHANNELS = 3

    fun toChw(hwc: ByteArray, side: Int): ByteArray {
        require(side > 0 && hwc.size == side * side * CHANNELS)
        val plane = side * side
        return ByteArray(hwc.size).also { chw ->
            for (channel in 0 until CHANNELS) for (pixel in 0 until plane) {
                chw[channel * plane + pixel] = hwc[pixel * CHANNELS + channel]
            }
        }
    }

    fun toHwc(chw: ByteArray, side: Int): ByteArray {
        require(side > 0 && chw.size == side * side * CHANNELS)
        val plane = side * side
        return ByteArray(chw.size).also { hwc ->
            for (channel in 0 until CHANNELS) for (pixel in 0 until plane) {
                hwc[pixel * CHANNELS + channel] = chw[channel * plane + pixel]
            }
        }
    }
}
