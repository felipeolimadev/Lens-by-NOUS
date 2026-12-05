package com.nous.camera.engine.modelhub
import android.content.Context
import com.nous.camera.core.model.ModelInstallState
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.NeuralModelFormat
import com.nous.camera.core.model.NeuralModelItemState
import com.nous.camera.core.model.NeuralModelSpec
import com.nous.camera.core.model.NousModelCatalog
import com.nous.camera.core.model.repository.ModelDownloadRepository
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.EnumMap
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
/**
 * Repositório offline-first para download sob demanda e validação de integridade
 * dos modelos LiteRT (.tflite / .onnx) hospedados no Hugging Face.
 */
class HuggingFaceModelRepository(
    private val context: Context,
    private val onBeforeDelete: (NeuralModelId) -> Unit = {},
) : ModelDownloadRepository {
    private val modelsDir = File(context.noBackupFilesDir, "models")
    private val perIdMutexes = EnumMap<NeuralModelId, Mutex>(NeuralModelId::class.java).apply {
        NeuralModelId.entries.forEach { put(it, Mutex()) }
    }
    private val activeDownloads = ConcurrentHashMap<NeuralModelId, Job>()
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _modelsState = MutableStateFlow<List<NeuralModelItemState>>(emptyList())
    override val modelsState: StateFlow<List<NeuralModelItemState>> = _modelsState.asStateFlow()
    init {
        refreshDiskState()
        repositoryScope.launch {
            NousModelCatalog.entries.forEach { spec ->
                mutexFor(spec.id).withLock {
                    runCatching { installBundledModel(spec) }
                }
            }
            refreshDiskState()
        }
    }
    override fun resolveInstalledModelPath(id: NeuralModelId): String? {
        val spec = NousModelCatalog.specFor(id)
        val target = modelFile(spec)
        return if (isValidInstalledFile(target, spec)) target.absolutePath else null
    }

    /**
     * Makes a packaged model available for a first offline inference without
     * requiring the Settings screen or any network access.
     */
    suspend fun ensureBundledModelAvailable(id: NeuralModelId): String? {
        val spec = NousModelCatalog.specFor(id)
        return mutexFor(id).withLock {
            val target = modelFile(spec)
            if (isValidInstalledFile(target, spec)) {
                updateItemState(id, ModelInstallState.Installed(target.absolutePath, target.length()))
                return@withLock target.absolutePath
            }
            withContext(Dispatchers.IO) {
                val installed = runCatching { installBundledModel(spec) }.getOrDefault(false)
                if (!installed || !isValidInstalledFile(target, spec)) {
                    null
                } else {
                    updateItemState(id, ModelInstallState.Installed(target.absolutePath, target.length()))
                    target.absolutePath
                }
            }
        }
    }

    override suspend fun downloadModel(id: NeuralModelId) {
        val spec = NousModelCatalog.specFor(id)
        mutexFor(id).withLock {
            val target = modelFile(spec)
            if (isValidInstalledFile(target, spec)) {
                updateItemState(id, ModelInstallState.Installed(target.absolutePath, target.length()))
                return@withLock
            }
            withContext(Dispatchers.IO) {
                if (installBundledModel(spec)) {
                    updateItemState(id, ModelInstallState.Installed(target.absolutePath, target.length()))
                    return@withContext
                }
                if (spec.bundledOnly) {
                    updateItemState(id, ModelInstallState.Failed("O modelo empacotado ${spec.title} não está disponível ou falhou na validação."))
                    return@withContext
                }
                val job = coroutineContext[Job]
                if (job != null) {
                    activeDownloads[id] = job
                }
                val partFile = partFile(spec)
                try {
                    modelsDir.mkdirs()
                    if (partFile.exists()) {
                        partFile.delete()
                    }
                    downloadAndVerifyToPart(spec, partFile)
                    movePartToTarget(partFile, target)
                    updateItemState(
                        id = id,
                        newState = ModelInstallState.Installed(
                            localPath = target.absolutePath,
                            sizeBytes = target.length(),
                        ),
                    )
                } catch (e: CancellationException) {
                    partFile.delete()
                    updateItemState(id, diskStateFor(spec))
                    throw e
                } catch (t: Throwable) {
                    partFile.delete()
                    val reason = t.message?.takeIf { it.isNotBlank() }
                        ?: "Não foi possível baixar ${spec.title}."
                    updateItemState(id, ModelInstallState.Failed(reason))
                } finally {
                    if (job != null) {
                        activeDownloads.remove(id, job)
                    }
                }
            }
        }
    }
    override suspend fun downloadUnifiedPipelinePack() {
        for (spec in NousModelCatalog.entries.filter { it.isEssential }) {
            if (!isValidInstalledFile(modelFile(spec), spec)) {
                downloadModel(spec.id)
            }
        }
    }
    override suspend fun deleteModel(id: NeuralModelId) {
        activeDownloads[id]?.cancelAndJoin()
        mutexFor(id).withLock {
            withContext(Dispatchers.IO) {
                onBeforeDelete(id)
                val spec = NousModelCatalog.specFor(id)
                modelFile(spec).delete()
                partFile(spec).delete()
                deleteMatchingXnnPackCaches(spec)
                refreshDiskState()
            }
        }
    }
    override fun refreshDiskState() {
        _modelsState.update { current ->
            val currentById = current.associateBy { it.spec.id }
            NousModelCatalog.entries.map { spec ->
                val existingState = currentById[spec.id]?.state
                val resolvedState = if (
                    activeDownloads.containsKey(spec.id) &&
                    existingState is ModelInstallState.Downloading
                ) {
                    existingState
                } else {
                    diskStateFor(spec)
                }
                NeuralModelItemState(spec = spec, state = resolvedState)
            }
        }
    }
    private fun mutexFor(id: NeuralModelId): Mutex =
        perIdMutexes.getValue(id)
    private fun modelFile(spec: NeuralModelSpec): File =
        File(modelsDir, spec.fileName)
    private fun partFile(spec: NeuralModelSpec): File =
        File(modelsDir, "${spec.fileName}.part")

    /** Copies a packaged model to private storage so inference runtimes can open a file path. */
    private fun installBundledModel(spec: NeuralModelSpec): Boolean {
        val assetPath = "$BUNDLED_MODELS_ASSET_DIR/${spec.fileName}"
        val bundledNames = context.assets.list(BUNDLED_MODELS_ASSET_DIR).orEmpty()
        if (spec.fileName !in bundledNames) return false

        modelsDir.mkdirs()
        val target = modelFile(spec)
        val part = File(modelsDir, "${spec.fileName}.bundle-${Thread.currentThread().id}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var copiedBytes = 0L
        try {
            context.assets.open(assetPath).use { input ->
                part.outputStream().buffered().use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copiedBytes += read
                    }
                }
            }
            if (copiedBytes != spec.sizeBytes ||
                !digest.digest().toLowerHex().equals(spec.sha256, ignoreCase = true) ||
                !isValidModelHeader(part, spec)
            ) {
                throw IOException("Asset empacotado invÃ¡lido para ${spec.title}.")
            }
            movePartToTarget(part, target)
            return true
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }
    private fun diskStateFor(spec: NeuralModelSpec): ModelInstallState {
        val target = modelFile(spec)
        return if (isValidInstalledFile(target, spec)) {
            ModelInstallState.Installed(target.absolutePath, target.length())
        } else {
            ModelInstallState.NotInstalled
        }
    }
    private fun isValidInstalledFile(file: File, spec: NeuralModelSpec): Boolean =
        file.isFile && file.length() == spec.sizeBytes && isValidModelHeader(file, spec)
    private fun isValidModelHeader(file: File, spec: NeuralModelSpec): Boolean = when (spec.format) {
        NeuralModelFormat.TFLITE -> hasValidTfl3Magic(file)
        NeuralModelFormat.ONNX -> file.length() >= 1_024L
    }
    private fun hasValidTfl3Magic(file: File): Boolean {
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(TFL3_HEADER_BYTES)
                var totalRead = 0
                while (totalRead < TFL3_HEADER_BYTES) {
                    val read = input.read(header, totalRead, TFL3_HEADER_BYTES - totalRead)
                    if (read <= 0) break
                    totalRead += read
                }
                totalRead == TFL3_HEADER_BYTES &&
                    header[4] == 'T'.code.toByte() &&
                    header[5] == 'F'.code.toByte() &&
                    header[6] == 'L'.code.toByte() &&
                    header[7] == '3'.code.toByte()
            }
        }.getOrDefault(false)
    }
    private suspend fun downloadAndVerifyToPart(spec: NeuralModelSpec, partFile: File) {
        val (connection, contentLength) = openVerifiedHttpsStream(spec.downloadUrl)
        try {
            val totalBytes = contentLength.takeIf { it > 0L } ?: spec.sizeBytes
            updateItemState(spec.id, ModelInstallState.Downloading(0L, totalBytes))
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var downloaded = 0L
            var lastEmitMs = monotonicMillis()
            connection.inputStream.use { input ->
                partFile.outputStream().use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        val nowMs = monotonicMillis()
                        if (nowMs - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                            lastEmitMs = nowMs
                            updateItemState(
                                spec.id,
                                ModelInstallState.Downloading(downloaded, totalBytes),
                            )
                        }
                    }
                    output.flush()
                }
            }
            updateItemState(spec.id, ModelInstallState.Downloading(downloaded, totalBytes))
            if (downloaded != spec.sizeBytes || partFile.length() != spec.sizeBytes) {
                throw IOException(
                    "Tamanho incompatível para ${spec.title}: esperado ${spec.sizeBytes} bytes, recebido $downloaded bytes.",
                )
            }
            val actualHash = digest.digest().toLowerHex()
            if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                throw IOException("Verificação SHA-256 falhou para ${spec.title}.")
            }
            if (!isValidModelHeader(partFile, spec)) {
                throw IOException("Arquivo baixado não possui assinatura TFL3 válida.")
            }
        } finally {
            connection.disconnect()
        }
    }
    private fun openVerifiedHttpsStream(initialUrl: String): Pair<HttpsURLConnection, Long> {
        var currentUrl = URL(initialUrl)
        var redirectCount = 0
        while (true) {
            validateTrustedHuggingFaceUrl(currentUrl)
            val connection = (currentUrl.openConnection() as? HttpsURLConnection)
                ?: throw IOException("Conexão HTTPS inválida para o servidor de modelos.")
            connection.requestMethod = "GET"
            connection.doOutput = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val responseCode = try {
                connection.responseCode
            } catch (t: Throwable) {
                connection.disconnect()
                throw t
            }
            if (responseCode in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                redirectCount += 1
                if (redirectCount > MAX_REDIRECTS) {
                    throw IOException("Limite de redirecionamentos HTTPS excedido ao baixar o modelo.")
                }
                if (location.isNullOrBlank()) {
                    throw IOException("Redirecionamento HTTPS sem cabeçalho Location.")
                }
                currentUrl = URL(currentUrl, location)
                continue
            }
            if (responseCode != HttpsURLConnection.HTTP_OK) {
                connection.disconnect()
                throw IOException("Erro HTTP $responseCode ao baixar o modelo.")
            }
            return connection to connection.contentLengthLong
        }
    }
    private fun validateTrustedHuggingFaceUrl(url: URL) {
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw IOException("Apenas conexões HTTPS são permitidas para baixar modelos.")
        }
        val host = url.host
        val isTrusted = host.equals("huggingface.co", ignoreCase = true) ||
            host.endsWith(".huggingface.co", ignoreCase = true) ||
            host.endsWith(".hf.co", ignoreCase = true)
        if (!isTrusted) {
            throw IOException("Host não autorizado para download de modelos: $host")
        }
    }
    private fun movePartToTarget(partFile: File, target: File) {
        try {
            Files.move(
                partFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: IOException) {
            if (target.exists() && !target.delete()) {
                throw IOException("Não foi possível substituir o arquivo anterior do modelo.")
            }
            if (!partFile.renameTo(target)) {
                Files.move(
                    partFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }
    private fun deleteMatchingXnnPackCaches(spec: NeuralModelSpec) {
        val prefix = "${spec.fileName}-"
        context.codeCacheDir.listFiles()?.forEach { file ->
            if (
                (file.name.startsWith(prefix) || file.name.startsWith(spec.fileName)) &&
                file.name.endsWith(XNNPACK_CACHE_SUFFIX)
            ) {
                file.delete()
            }
        }
    }
    private fun updateItemState(id: NeuralModelId, newState: ModelInstallState) {
        _modelsState.update { items ->
            items.map { item ->
                if (item.spec.id == id) item.copy(state = newState) else item
            }
        }
    }
    private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
    private fun ByteArray.toLowerHex(): String {
        val out = CharArray(size * 2)
        for (i in indices) {
            val value = this[i].toInt() and 0xFF
            out[i * 2] = HEX_DIGITS[value ushr 4]
            out[i * 2 + 1] = HEX_DIGITS[value and 0x0F]
        }
        return String(out)
    }
    companion object {
        private const val BUNDLED_MODELS_ASSET_DIR = "models"
        private const val XNNPACK_CACHE_SUFFIX = ".xnnpack_cache"
        private const val TFL3_HEADER_BYTES = 8
        private const val STREAM_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_THROTTLE_MS = 80L
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 45_000
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
    }
}
