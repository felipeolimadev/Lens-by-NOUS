package com.nous.camera.feature.tests

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.SkippedOperation
import com.nous.camera.di.AppContainer
import com.nous.camera.engine.router.CurveParameterMaps
import com.nous.camera.engine.router.NativeResolutionProcessor
import java.io.File
import java.io.OutputStream
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Experimental forced-route comparison. It never registers models with Auto,
 * never substitutes a different neural model, and never uploads photos/weights.
 */
internal class ExposureBenchmarkLab(context: Context, private val container: AppContainer) {
    private val root = File(context.noBackupFilesDir, "exposure-benchmark-results-v1")
    private val models = ExposureBenchmarkModels(context)
    private val mutex = Mutex()
    private val renderer = NativeResolutionProcessor()
    fun availableCount(): Int = ExposureCandidate.entries.count { it == ExposureCandidate.HVI_GENERAL || models.file(it) != null }
    fun hasResults(): Boolean = File(root, "manifest.json").isFile
    suspend fun importPack(uri: Uri): Int = mutex.withLock { models.importPack(uri) }
    suspend fun run(progress: suspend (String) -> Unit) = mutex.withLock {
        // Reuse the exact completed web corpus; do not destroy earlier P1 results.
        val sourceStore = container.photoTestSession
        check(sourceStore.snapshot().slots.all { it.completed && !it.pending && it.attempt != null &&
            sourceStore.isImported(it.scenario, checkNotNull(it.attempt)) }) {
            "Conclua primeiro as nove amostras da internet na sessão de testes."
        }
        withContext(Dispatchers.IO) {
            check(root.parentFile?.usableSpace ?: 0L > 768L * 1024 * 1024) {
                "Libere pelo menos 768 MB para os resultados."
            }
        }
        val work = File(root.parentFile, "exposure-benchmark-run-${java.util.UUID.randomUUID()}")
        check(work.mkdirs())
        try {
            val rows = JSONArray()
            val sources = JSONObject()
            val modelStatus = JSONObject()
            val env = OrtEnvironment.getEnvironment()
            val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            try {
                withContext(Dispatchers.IO) {
                    for (s in TestScenario.entries) {
                        val dir = File(work, "scenarios/${s.id}").apply { mkdirs() }
                        val original = checkNotNull(sourceStore.completedImage(s, false))
                        val prior = checkNotNull(sourceStore.completedImage(s, true))
                        original.copyTo(File(dir, "original.jpg"))
                        prior.copyTo(File(dir, "baseline-p1.jpg"))
                        val capture = File(original.parentFile, "capture.json")
                        if (capture.isFile) capture.copyTo(File(dir, "baseline-capture.json"))
                        sources.put(s.id, ExposureBenchmarkModels.sha256(original))
                    }
                }
                for ((mi, candidate) in ExposureCandidate.entries.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val path = models.file(candidate) ?: if (candidate == ExposureCandidate.HVI_GENERAL) {
                        container.modelDownloadRepository.ensureBundledModelAvailable(NeuralModelId.HVI_CIDNET_GENERALIZATION)?.let(::File)
                    } else null
                    if (path == null) {
                        modelStatus.put(candidate.id, JSONObject().put("status", "missing").put("source", candidate.source))
                        continue
                    }
                    val digest = withContext(Dispatchers.IO) { ExposureBenchmarkModels.sha256(path) }
                    val meta = models.metadata(candidate) ?: JSONObject().put("source", candidate.source)
                        .put("revision", "bundled-production-model").put("sha256", digest)
                    if (meta.getString("sha256") != digest) {
                        modelStatus.put(candidate.id, JSONObject().put("status", "hash_mismatch"))
                        continue
                    }
                    try {
                        withContext(dispatcher) {
                            val setup = SystemClock.elapsedRealtime()
                            OrtSession.SessionOptions().use { options ->
                                options.setIntraOpNumThreads(2)
                                options.setInterOpNumThreads(1)
                                env.createSession(path.absolutePath, options).use { session ->
                                    val sessionMs = SystemClock.elapsedRealtime() - setup
                                    val input = session.inputNames.single()
                                    val output = session.outputNames.single()
                                    fun contract(info: TensorInfo) = info.type == OnnxJavaType.FLOAT &&
                                        info.shape.size == 4 && info.shape[1] == 3L &&
                                        (info.shape[0] == 1L || info.shape[0] < 0) &&
                                        info.shape.drop(2).all { it == SIDE.toLong() || it < 0 }
                                    check(contract(session.inputInfo.getValue(input).info as TensorInfo) &&
                                        contract(session.outputInfo.getValue(output).info as TensorInfo)) { "Contrato RGB NCHW 384 incompatível." }
                                    modelStatus.put(candidate.id, meta.put("status", "session_opened").put("session_ms", sessionMs)
                                        .put("provider", "ONNX Runtime CPU").put("threads", 2))
                                    for ((si, s) in TestScenario.entries.withIndex()) {
                                        currentCoroutineContext().ensureActive()
                                        progress("${mi+1}/${ExposureCandidate.entries.size} · ${candidate.label} · ${si+1}/9 · ${s.title}")
                                        val dir = File(work, "scenarios/${s.id}/${candidate.id}").apply { mkdirs() }
                                        val entry = JSONObject().put("scenario", s.id).put("model", candidate.id)
                                            .put("source_sha256", sources.getString(s.id)).put("model_sha256", digest)
                                        try {
                                            compare(session, input, env, File(dir.parentFile, "original.jpg"), dir, entry)
                                        } catch (c: CancellationException) { throw c }
                                        catch (e: Exception) {
                                            entry.put("status", "failed").put("error", e.javaClass.simpleName)
                                        }
                                        File(dir, "metrics.json").writeText(entry.toString(2))
                                        rows.put(entry)
                                    }
                                }
                            }
                        }
                    } catch (c: CancellationException) { throw c }
                    catch (e: Exception) {
                        modelStatus.put(candidate.id, meta.put("status", "session_failed").put("error", e.javaClass.simpleName))
                    }
                }
            } finally { dispatcher.close() }
            val manifest = JSONObject().put("schema", "lens-exposure-benchmark-v1")
                .put("pipeline_revision", com.nous.camera.core.model.PhotonicPipeline.REVISION)
                .put("device", android.os.Build.MODEL).put("sdk", android.os.Build.VERSION.SDK_INT)
                .put("proxy_side", SIDE).put("proxy_padding", "edge_replication_right_bottom")
                .put("backend", "ONNX Runtime CPU; 2 intra-op threads")
                .put("protocol", "forced candidates, same native guided RGB gain renderer, P1 gate, no fallback")
                .put("baseline", "previously saved automatic output; inspect baseline-capture.json for revision")
                .put("restoration_limit", "native guided gain does not reproduce full-resolution neural deblur/denoise; inspect direct proxy too")
                .put("sources", sources).put("models", modelStatus).put("results", rows)
            withContext(Dispatchers.IO) {
                File(work, "manifest.json").writeText(manifest.toString(2))
                val backup = File(root.parentFile, "exposure-benchmark-backup-${java.util.UUID.randomUUID()}")
                if (root.exists()) check(root.renameTo(backup))
                if (!work.renameTo(root)) {
                    if (backup.exists()) check(backup.renameTo(root))
                    error("Falha ao salvar os resultados.")
                }
                backup.deleteRecursively()
            }
        } finally { work.deleteRecursively() }
    }

    private suspend fun compare(session: OrtSession, inputName: String, env: OrtEnvironment,
        originalFile: File, dir: File, entry: JSONObject) {
        val buffers = container.mediaLoader.loadPhoto(Uri.fromFile(originalFile))
        val original = buffers.nativeBitmap
        var candidate: Bitmap? = null
        val start = SystemClock.elapsedRealtime()
        try {
            val diagnosis = container.imageAnalyzer.analyze(buffers.previewBitmap).copy(
                width = original.width, height = original.height, hasRawBurst = false)
            val scale = minOf(1f, SIDE.toFloat() / maxOf(original.width, original.height))
            val w = (original.width * scale).roundToInt().coerceIn(1, SIDE)
            val h = (original.height * scale).roundToInt().coerceIn(1, SIDE)
            val proxy = Bitmap.createScaledBitmap(original, w, h, true)
            val pixels = IntArray(w*h)
            try { proxy.getPixels(pixels, 0, w, 0, 0, w, h) } finally { if (proxy !== original) proxy.recycle() }
            val plane = SIDE*SIDE
            val tensor = FloatArray(plane*3)
            val rgb = FloatArray(w*h*3)
            for (y in 0 until SIDE) for (x in 0 until SIDE) {
                val p = pixels[y.coerceAtMost(h-1)*w+x.coerceAtMost(w-1)]
                val i = y*SIDE+x
                tensor[i] = (p ushr 16 and 255)/255f
                tensor[plane+i] = (p ushr 8 and 255)/255f
                tensor[2*plane+i] = (p and 255)/255f
                if (x<w && y<h) for (c in 0..2) rgb[(y*w+x)*3+c] = tensor[c*plane+i]
            }
            var enhanced: FloatArray? = null
            val timing = JSONArray()
            repeat(2) {
                val t = SystemClock.elapsedRealtime()
                OnnxTensor.createTensor(env, FloatBuffer.wrap(tensor), longArrayOf(1,3,SIDE.toLong(),SIDE.toLong())).use { input ->
                    session.run(mapOf(inputName to input)).use { result ->
                        val output = result.get(0) as OnnxTensor
                        val info = output.info as TensorInfo
                        check(info.shape.contentEquals(longArrayOf(1,3,SIDE.toLong(),SIDE.toLong()))) { "Dimensão de saída inválida." }
                        val floats = output.floatBuffer
                        check(floats.remaining() == plane*3)
                        val values = FloatArray(plane*3)
                        floats.get(values)
                        check(values.all(Float::isFinite)) { "Saída não finita." }
                        enhanced = values
                    }
                }
                timing.put(SystemClock.elapsedRealtime()-t)
                currentCoroutineContext().ensureActive()
            }
            entry.put("inference_ms", timing).put("proxy_width", w).put("proxy_height", h)
            val output = checkNotNull(enhanced)
            val outRgb = FloatArray(w*h*3)
            val outPixels = IntArray(w*h)
            for (y in 0 until h) for (x in 0 until w) {
                val i = y*w+x
                for (c in 0..2) outRgb[i*3+c] = output[c*plane+y*SIDE+x].coerceIn(0f,1f)
                fun byte(c: Int) = (outRgb[i*3+c]*255).roundToInt()
                outPixels[i] = (0xff shl 24) or (byte(0) shl 16) or (byte(1) shl 8) or byte(2)
            }
            val rawProxy = Bitmap.createBitmap(outPixels,w,h,Bitmap.Config.ARGB_8888)
            try { save(rawProxy, File(dir,"model-proxy.png"), Bitmap.CompressFormat.PNG) } finally { rawProxy.recycle() }
            val nativePixels = IntArray(original.width*original.height)
            original.getPixels(nativePixels,0,original.width,0,0,original.width,original.height)
            val renderStart = SystemClock.elapsedRealtime()
            renderer.applyZeroDceCurveMaps(nativePixels, original.width, original.height,
                CurveParameterMaps(w,h,emptyArray(),"ONNX Runtime CPU",timing.getLong(1),outRgb,rgb))
            candidate = Bitmap.createBitmap(nativePixels,original.width,original.height,Bitmap.Config.ARGB_8888)
            val rendered = checkNotNull(candidate)
            entry.put("native_render_ms",SystemClock.elapsedRealtime()-renderStart)
            save(rendered, File(dir,"candidate-before-gate.jpg"))
            val operation = OperationType.EXPOSURE_AND_CCM_RECOVERY
            val plan = EnhancementPlan(diagnosis.sceneProfile,"Experimental forced exposure",false,
                listOf(PlannedOperation(operation,1f,"Same model comparison protocol")),
                OperationType.entries.filter { it!=operation }.map { SkippedOperation(it,"Isolated benchmark") })
            val trials = JSONArray()
            var accepted = false
            for (alpha in listOf(1f,.75f,.5f,.25f,.125f)) {
                currentCoroutineContext().ensureActive()
                val trial = container.orchestrator.blendForExport(original, rendered, alpha)
                var checked: Bitmap? = null
                try {
                    val result = container.qualityValidator.validate(original,trial,diagnosis,plan,"ONNX Runtime CPU",SystemClock.elapsedRealtime()-start)
                    checked = result.validatedBitmap
                    val q = result.report
                    trials.put(JSONObject().put("alpha",alpha.toDouble()).put("passed",q.passed)
                        .put("ssim",q.structuralSimilarity.toDouble()).put("clip_delta",q.highlightClipDelta.toDouble())
                        .put("notes",JSONArray(q.adjustmentNotes)))
                    if (q.passed && q.recommendedAlpha >= .999f) {
                        save(result.validatedBitmap,File(dir,"processed.jpg"))
                        entry.put("status","accepted").put("selected_alpha",alpha.toDouble())
                        accepted = true
                        break
                    }
                } finally {
                    if (checked != null && checked !== trial && checked !== original && checked !== rendered && !checked.isRecycled) checked.recycle()
                    if (trial !== original && trial !== rendered && !trial.isRecycled) trial.recycle()
                }
            }
            if (!accepted) {
                save(original,File(dir,"processed.jpg"))
                entry.put("status","rejected").put("selected_alpha",0)
            }
            entry.put("trials",trials).put("scene",diagnosis.sceneProfile.name)
                .put("mean_luminance",diagnosis.meanLuminance.toDouble()).put("noise",diagnosis.noiseEstimate.toDouble())
                .put("sampled_pss_kb",Debug.getPss()).put("total_ms",SystemClock.elapsedRealtime()-start)
        } finally {
            listOfNotNull(candidate, original, buffers.previewBitmap).distinct().forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun save(bitmap: Bitmap, file: File, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG) {
        file.outputStream().use { check(bitmap.compress(format,95,it)) }
    }

    suspend fun export(destination: OutputStream) = mutex.withLock {
        withContext(Dispatchers.IO) {
            check(hasResults())
            ZipOutputStream(destination).use { zip ->
                root.walkTopDown().filter { it.isFile }.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.relativeTo(root).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    companion object { private const val SIDE = 384 }
}
