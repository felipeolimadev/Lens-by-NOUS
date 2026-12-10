package com.nous.camera.feature.tests

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.AtomicFile
import com.nous.camera.core.model.EnhancementResult
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class TestScenario(val id: String, val title: String, val instruction: String) {
    DAYLIGHT("daylight", "Luz do dia", "Fotografe uma paisagem com detalhes e áreas claras e escuras."),
    BACKLIT("backlit", "Retrato em contraluz", "Pessoa de frente para a câmera, com janela ou céu claro atrás. Evite flash."),
    NIGHT("night", "Noite subexposta", "Ambiente pouco iluminado, com detalhes visíveis a olho nu; segure o celular firme."),
    LOW_KEY("low_key", "Noite com luzes fortes", "Cena intencionalmente escura com uma fonte de luz brilhante."),
    INDOOR("indoor", "Luz artificial", "Ambiente interno com luz quente e fria, objetos de cores conhecidas."),
    MOTION("motion", "Objeto em movimento", "Fotografe um objeto em movimento mantendo o celular firme."),
    PORTRAIT("portrait_orientation", "Orientação retrato", "Celular na vertical, objeto com texto ou direção claramente reconhecível."),
    LANDSCAPE("landscape_orientation", "Orientação paisagem", "Celular na horizontal, mesmo tipo de objeto com direção reconhecível."),
    FRONT("front_camera", "Câmera frontal", "Use a câmera frontal, em luz normal, com um rosto visível.");

    companion object {
        fun fromId(id: String): TestScenario = entries.first { it.id == id }
    }
}

data class TestSlot(val scenario: TestScenario, val attempt: String?, val completed: Boolean, val pending: Boolean, val stale: Boolean = false)
data class TestSessionSnapshot(val slots: List<TestSlot>, val hasDiagnostics: Boolean) {
    val completed: Int get() = slots.count { it.completed && !it.stale }
    val allCompleted: Boolean get() = slots.all { it.completed && !it.pending && !it.stale }
}

/** The session lives in noBackupFilesDir, not cache or the gallery. Commit markers are written last. */
class PhotoTestSessionStore(context: Context) {
    private val root = File(context.noBackupFilesDir, "photo-test-session-v1")
    private val lock = Mutex()
    private val diagnosticFile get() = File(root, "device-diagnostics.json")
    private val attemptPattern = Regex("[0-9]{13}-[a-f0-9-]{36}")

    private fun slot(s: TestScenario) = File(root, s.id)
    private fun directory(s: TestScenario, attempt: String): File {
        require(attemptPattern.matches(attempt))
        return File(slot(s), attempt)
    }

    fun newAttempt(s: TestScenario): String =
        "${System.currentTimeMillis()}-${UUID.randomUUID()}".also {
            check(directory(s, it).mkdirs())
        }

    fun captureFile(s: TestScenario, attempt: String): Pair<File, Uri> {
        val dir = directory(s, attempt)
        check(dir.isDirectory && !File(dir, "captured").exists()) { "Captura já registrada." }
        val file = File(dir, "original.jpg")
        return file to Uri.fromFile(file)
    }

    /** Called immediately after CameraX confirms the JPEG is saved, before optional RAW handoff. */
    fun markCaptured(s: TestScenario, attempt: String, cameraId: String?, rotation: Int, lens: String, rawEligible: Boolean) {
        val dir = directory(s, attempt)
        check(File(dir, "original.jpg").length() > 0)
        val captureContext = JSONObject()
            .put("camera_id", cameraId ?: JSONObject.NULL)
            .put("target_surface_rotation", rotation)
            .put("target_rotation_degrees", when (rotation) { 1 -> 90; 2 -> 180; 3 -> 270; else -> 0 })
            .put("lens_facing", lens)
            .put("raw_scene_eligible", rawEligible)
        writeText(File(dir, "capture-context.json"), captureContext.toString(2))
        writeText(File(dir, "captured"), "1")
    }

    /** Imported web samples are never reported as camera captures. */
    fun isImported(s: TestScenario, attempt: String): Boolean =
        File(directory(s, attempt), "external-source.json").isFile

    suspend fun importBenchmark(s: TestScenario): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = snapshot().slots.first { it.scenario == s }
            val existing = current.attempt
            if (current.pending && existing != null) {
                check(isImported(s, existing)) { "Há uma captura real pendente. Retome-a primeiro." }
                return@withLock existing
            }
            val attempt = newAttempt(s)
            val dir = directory(s, attempt)
            try {
                // A replay keeps byte-identical source and licensing, avoiding network variance.
                val prior = attempts(s).firstOrNull(::isComplete)
                    ?.takeIf { File(it, "external-source.json").isFile }
                if (prior != null) {
                    atomicWrite(File(dir, "original.jpg")) { out ->
                        File(prior, "original.jpg").inputStream().use { it.copyTo(out) }
                    }
                    writeText(File(dir, "external-source.json"), File(prior, "external-source.json").readText())
                } else {
                    val provenance = WebPhotoBenchmark.download(s, File(dir, "original.jpg"))
                    writeText(File(dir, "external-source.json"), provenance.toString(2))
                }
                writeText(File(dir, "captured"), "1")
                attempt
            } catch (error: Throwable) {
                dir.deleteRecursively()
                throw error
            }
        }
    }

    fun completedImage(s: TestScenario, processed: Boolean): File? =
        attempts(s).firstOrNull(::isComplete)?.let { File(it, if (processed) "processed.jpg" else "original.jpg") }

    fun source(s: TestScenario, attempt: String): String = Uri.fromFile(File(directory(s, attempt), "original.jpg")).toString()

    fun snapshot(): TestSessionSnapshot = TestSessionSnapshot(TestScenario.entries.map { s ->
        val dirs = attempts(s)
        val newest = dirs.firstOrNull { File(it, "captured").exists() && File(it, "original.jpg").length() > 0 }
        val complete = dirs.firstOrNull(::isComplete)
        val pending = newest != null && !isComplete(newest)
        val stale = complete != null && File(complete, "external-source.json").isFile &&
            runCatching { JSONObject(File(complete, "capture.json").readText()).optString("pipeline_revision") }
                .getOrDefault("") != com.nous.camera.core.model.PhotonicPipeline.REVISION
        TestSlot(s, (newest ?: complete)?.name, complete != null, pending, stale)
    }, diagnosticFile.isFile)

    private fun attempts(s: TestScenario): List<File> =
        slot(s).listFiles()?.filter { it.isDirectory && attemptPattern.matches(it.name) }
            ?.sortedByDescending { it.name }.orEmpty()

    private fun isComplete(dir: File): Boolean =
        File(dir, "complete").isFile && listOf("original.jpg", "processed.jpg", "processing-log.txt", "capture.json")
            .all { File(dir, it).length() > 0 }

    suspend fun complete(s: TestScenario, attempt: String, result: EnhancementResult, metadata: JSONObject) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val dir = directory(s, attempt)
                check(File(dir, "captured").isFile && File(dir, "original.jpg").length() > 0)
                if (!isComplete(dir)) {
                    atomicWrite(File(dir, "processed.jpg")) { out ->
                        check(result.nativeEnhanced.compress(Bitmap.CompressFormat.JPEG, 95, out))
                    }
                    result.benchmarkCandidateJpeg?.let { jpeg ->
                        atomicWrite(File(dir, "candidate-before-gate.jpg")) { it.write(jpeg) }
                        metadata.put("candidate_preview", "unchecked_router_output_max_side_1024_jpeg_not_final")
                    }
                    metadata.put("quality_notes", JSONArray(result.qualityReport.adjustmentNotes))
                    writeText(File(dir, "processing-log.txt"), result.processingLog + "\ntest.scenario=${s.id}\nui.final_intensity_percent=100\n")
                    val captureContext = File(dir, "capture-context.json")
                    if (captureContext.isFile) metadata.put("camera_capture_context", JSONObject(captureContext.readText()))
                    val externalSource = File(dir, "external-source.json")
                    if (externalSource.isFile) {
                        metadata.put("source", "imported")
                        metadata.put("benchmark_source", JSONObject(externalSource.readText()))
                        metadata.put("device_camera_capture_tested", false)
                    }
                    metadata.put("requested_scenario", s.id)
                    metadata.put("output_intensity_percent", 100)
                    metadata.put("test_output", "quality_gate_selected_auto_output_at_100_percent")
                    metadata.put("original_exif_preserved", true)
                    metadata.put("processed_exif", "normalized_pixels_no_source_exif_copy")
                    writeText(File(dir, "capture.json"), metadata.toString(2))
                    writeText(File(dir, "complete"), "1")
                    // Replace a prior sample only after the new sample is fully committed.
                    attempts(s).filter { it != dir }.forEach { it.deleteRecursively() }
                    diagnosticFile.delete()
                }
                Unit
            }
        }

    suspend fun saveDiagnostics(report: String) = withContext(Dispatchers.IO) {
        lock.withLock { JSONObject(report); root.mkdirs(); writeText(diagnosticFile, report) }
    }

    suspend fun exportZip(destination: OutputStream) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(snapshot().allCompleted) { "Conclua todos os cenários." }
            check(diagnosticFile.isFile) { "Execute o diagnóstico." }
            ZipOutputStream(destination).use { zip ->
                val manifest = JSONObject().put("schema_version", 3)
                    .put("pipeline_revision", com.nous.camera.core.model.PhotonicPipeline.REVISION)
                    .put("candidate_preview_optional", true)
                    .put("app_version", com.nous.camera.BuildConfig.VERSION_NAME)
                    .put("export_epoch_ms", System.currentTimeMillis())
                    .put("scenarios", JSONArray(TestScenario.entries.map { it.id }))
                    .put("originals_contain_source_exif", true)
                    .put("raw_frame_pixels_included", false)
                    .put("processed_intensity_percent", 100)
                    .put("notes", "Scenario labels describe intended test conditions. Imported web samples test post-processing, not the device camera, RAW, or live capture. See benchmark_source for attribution and license. RAW buffers are volatile and not exported.")
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                fun add(file: File, name: String) {
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                add(diagnosticFile, "device-diagnostics.json")
                for (s in TestScenario.entries) {
                    val dir = attempts(s).first(::isComplete)
                    for (name in listOf("original.jpg", "processed.jpg", "processing-log.txt", "capture.json", "candidate-before-gate.jpg")) {
                        if (!File(dir, name).isFile && name == "candidate-before-gate.jpg") continue
                        add(File(dir, name), "scenarios/${s.id}/$name")
                    }
                }
            }
        }
    }

    suspend fun reset() = withContext(Dispatchers.IO) { lock.withLock {
        check(!root.exists() || root.deleteRecursively()) { "Não foi possível limpar a sessão." }
    } }

    private fun writeText(file: File, value: String) = atomicWrite(file) { it.write(value.toByteArray(Charsets.UTF_8)) }
    private fun atomicWrite(file: File, write: (OutputStream) -> Unit) {
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            write(out)
            atomic.finishWrite(out)
        } catch (error: Throwable) {
            atomic.failWrite(out)
            throw error
        }
    }
}
