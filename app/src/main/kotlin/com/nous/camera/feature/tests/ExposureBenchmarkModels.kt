package com.nous.camera.feature.tests

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class ExposureCandidate(val id: String, val label: String, val source: String) {
    LITEIE("liteie", "LiteIE", "https://github.com/mubaisam/LiteIE"),
    SCI("sci_medium", "SCI Medium", "https://github.com/vis-opt-group/SCI"),
    IAT_LOW("iat_lol_v2", "IAT LOL-v2", "https://huggingface.co/eleasm/IAT-ONNX"),
    IAT_EXPOSURE("iat_exposure", "IAT Exposure", "https://huggingface.co/eleasm/IAT-ONNX"),
    HVI_SICE("hvi_sice", "HVI-CIDNet SICE", "https://huggingface.co/Fediory/HVI-CIDNet-SICE"),
    HVI_GENERAL("hvi_generalization", "HVI-CIDNet Generalization", "https://huggingface.co/Fediory/HVI-CIDNet-Generalization"),
    DARKIR("darkir_m", "DarkIR-M", "https://github.com/cidautai/DarkIR");

    val filename: String get() = "$id.onnx"
}

/** Private, explicitly imported research artifacts. Never read from the production model catalog. */
internal class ExposureBenchmarkModels(private val context: Context) {
    private val root = File(context.noBackupFilesDir, "exposure-benchmark-models-v1")
    private val maxModelBytes = 96L * 1024 * 1024
    private val maxPackBytes = 320L * 1024 * 1024
    fun file(candidate: ExposureCandidate): File? = File(root, candidate.filename).takeIf { it.isFile }
    fun metadata(candidate: ExposureCandidate): JSONObject? = runCatching {
        JSONObject(File(root, "manifest.json").readText()).getJSONObject("models").getJSONObject(candidate.id)
    }.getOrNull()

    suspend fun importPack(uri: Uri): Int = withContext(Dispatchers.IO) {
        val staging = File(root.parentFile, "exposure-benchmark-import-${java.util.UUID.randomUUID()}")
        check(staging.mkdirs())
        try {
            val allowed = ExposureCandidate.entries.map { it.filename }.toSet() + "manifest.json"
            val seen = mutableSetOf<String>()
            var total = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zip ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = zip.nextEntry ?: break
                        check(!entry.isDirectory && entry.name in allowed && seen.add(entry.name)) { "Arquivo inesperado ou duplicado." }
                        val limit = if (entry.name == "manifest.json") 64L * 1024 else maxModelBytes
                        var size = 0L
                        File(staging, entry.name).outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = zip.read(buf)
                                if (n < 0) break
                                size += n; total += n
                                check(size <= limit && total <= maxPackBytes) { "Pacote de modelos excede o limite." }
                                out.write(buf, 0, n)
                            }
                        }
                        check(size > 0)
                        zip.closeEntry()
                    }
                }
            } ?: error("Não foi possível abrir o pacote.")
            val manifest = JSONObject(File(staging, "manifest.json").readText())
            check(manifest.getString("schema") == "lens-exposure-model-pack-v1")
            val models = manifest.getJSONObject("models")
            val expected = mutableSetOf("manifest.json")
            val keys = models.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val candidate = ExposureCandidate.entries.singleOrNull { it.id == id } ?: error("Modelo desconhecido.")
                val meta = models.getJSONObject(id)
                check(meta.getString("source") == candidate.source)
                check(meta.getString("revision").isNotBlank())
                check(meta.getString("checkpoint_sha256").matches(Regex("[a-f0-9]{64}")))
                check(meta.getString("contract") == "rgb01_nchw_384")
                check(meta.getString("sha256") == sha256(File(staging, candidate.filename))) { "SHA-256 incorreto: $id" }
                expected += candidate.filename
            }
            check(expected == seen && expected.size > 1) { "Manifesto não corresponde aos arquivos." }
            // The manifest provides traceability, not a guarantee of legal permission or trusted weights.
            val backup = File(root.parentFile, "exposure-benchmark-backup-${java.util.UUID.randomUUID()}")
            if (root.exists()) check(root.renameTo(backup))
            if (!staging.renameTo(root)) {
                if (backup.exists()) check(backup.renameTo(root))
                error("Falha ao instalar o pacote.")
            }
            backup.deleteRecursively()
            expected.size - 1
        } finally { staging.deleteRecursively() }
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val bytes = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    md.update(bytes, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
