package com.nous.camera.core.model

/**
 * Identificadores oficiais dos modelos neurais LiteRT baixados sob demanda via Hugging Face.
 */
enum class NeuralModelId(val fileName: String) {
    ZERO_DCE_FP16("zerodce_512_fp16.tflite"),
    VDSR_DETAIL_FP16("vdsr_256_fp16.tflite"),
    U2NET_MATTING_FP16("u2net_fp16.tflite"),
}

/**
 * Especificação auditável e hash SHA-256 de cada modelo público no Hugging Face.
 */
data class NeuralModelSpec(
    val id: NeuralModelId,
    val title: String,
    val repoId: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val roleSummary: String,
    val isEssential: Boolean,
) {
    val fileName: String get() = id.fileName
}

/**
 * Catálogo fechado de modelos LiteRT compatíveis com GPU/CPU no dispositivo.
 */
object NousModelCatalog {
    val entries: List<NeuralModelSpec> = listOf(
        NeuralModelSpec(
            id = NeuralModelId.ZERO_DCE_FP16,
            title = "Zero-DCE++ Tonal FP16",
            repoId = "mlboydaisuke/zero-dce-litert",
            downloadUrl = "https://huggingface.co/mlboydaisuke/zero-dce-litert/resolve/main/zerodce_512_fp16.tflite",
            sha256 = "b440524026213a6e8c522232099ebb04ebb5b29c59ae90911df708e3208dbe0f",
            sizeBytes = 178_900L,
            roleSummary = "Recuperação de exposição e sombras em proxy 512p com 58 nós nativos em GPU.",
            isEssential = true,
        ),
        NeuralModelSpec(
            id = NeuralModelId.VDSR_DETAIL_FP16,
            title = "VDSR Micro-Nitidez FP16",
            repoId = "mlboydaisuke/vdsr-litert",
            downloadUrl = "https://huggingface.co/mlboydaisuke/vdsr-litert/resolve/main/vdsr_256_fp16.tflite",
            sha256 = "a80acd9b89919c1ac6e7a72121fe42288f6072de8e5fd40bbadfdd7dfc2ad7ae",
            sizeBytes = 1_354_192L,
            roleSummary = "Refinamento neural residual de luminância (Y) sem alterar textura facial ou cores.",
            isEssential = true,
        ),
        NeuralModelSpec(
            id = NeuralModelId.U2NET_MATTING_FP16,
            title = "U2-Net Segmentação de Sujeito FP16",
            repoId = "mlboydaisuke/U-2-Net-LiteRT",
            downloadUrl = "https://huggingface.co/mlboydaisuke/U-2-Net-LiteRT/resolve/main/u2net_fp16.tflite",
            sha256 = "dd338f190a538ca3de9792b20b7617038cd56f8e440f38ff25da5554f32b9df2",
            sizeBytes = 88_230_272L,
            roleSummary = "Máscara alfa contínua de corpo e cabelo para separar sujeito e fundo sem halos.",
            isEssential = false,
        ),
    )

    fun specFor(id: NeuralModelId): NeuralModelSpec =
        entries.first { it.id == id }
}

/**
 * Estado local de instalação e integridade de cada arquivo .tflite no armazenamento interno.
 */
sealed interface ModelInstallState {
    data object NotInstalled : ModelInstallState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : ModelInstallState {
        val progressFraction: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    data class Installed(
        val localPath: String,
        val sizeBytes: Long,
    ) : ModelInstallState

    data class Failed(
        val message: String,
    ) : ModelInstallState
}

data class NeuralModelItemState(
    val spec: NeuralModelSpec,
    val state: ModelInstallState,
)
