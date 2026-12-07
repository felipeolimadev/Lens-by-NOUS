package com.nous.camera.core.model
/**
 * Identificadores dos modelos neurais suportados pelo aplicativo.
 */
enum class NeuralModelId(val fileName: String) {
    ADAPTIVE_PHOTO_NET_INT8("adaptive_photo_mobile_int8_qdq.onnx"),
    ZERO_DCE_FP16("zerodce_512_fp16.tflite"),
    VDSR_DETAIL_FP16("purephoto_span_4x.onnx"),
    U2NET_MATTING_FP16("u2net_fp16.tflite"),
    // Novos modelos da pipeline unificada e obrigatória (PH-02)
    IAT_EXPOSURE("iat_exposure.onnx"),
    ADAPTIVE_3DLUT("adaptive_3dlut.onnx"),
    DEPTH_ANYTHING_V2_SMALL("depth_anything_v2_small.onnx"),
    HVI_CIDNET_GENERALIZATION("hvi_cidnet_generalization.onnx"),
    REAL_ESRGAN_GENERAL_X4V3("Real-ESRGAN-General-x4v3.onnx"),
    CODEFORMER_FP16("codeformer_fp16.tflite"),
    MOBILEFACENET_INT8("mobilefacenet_int8.tflite"),
}
/**
 * Especificação auditável e hash SHA-256 de cada modelo público no Hugging Face.
 *
 * NOTA CRÍTICA (PH-02): Modelos com sha256 = "0..." e sizeBytes = 0L são PLACEHOLDERS.
 * ANTES DE RELEASE: executar tools/export_models/export_models.py para cada modelo,
 * hospedar os artefatos reais no Hugging Face (repos listados em repoId), e preencher
 * sha256 e sizeBytes reais no catálogo. URLs de download (downloadUrl) de modelos
 * nao empacotados DEVEM apontar para artefatos reais em
 * https://huggingface.co/<repoId>/resolve/main/<fileName>. Modelos bundledOnly usam
 * essa URL como origem de atribuicao e nunca baixam em runtime.
 * NUNCA commitar placeholders em build de release.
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
    val format: NeuralModelFormat = NeuralModelFormat.TFLITE,
    val bundledOnly: Boolean = false,
    val licenseSpdx: String? = null,
    val attribution: String? = null,
    val graphNodeCount: Int? = null,
    val inputShape: String? = null,
    val outputShape: String? = null,
) {
    val fileName: String get() = id.fileName
}
enum class NeuralModelFormat { TFLITE, ONNX }
/**
 * Catálogo fechado de modelos LiteRT compatíveis com GPU/CPU no dispositivo.
 *
 * Specs podem ser essenciais ou opcionais. Modelos ainda sem artefato verificado
 * permanecem desabilitados para download e nao sao contados como parte do pack local.
 */
object NousModelCatalog {
    val entries: List<NeuralModelSpec> = listOf(
        NeuralModelSpec(
            id = NeuralModelId.ADAPTIVE_PHOTO_NET_INT8,
            title = "AdaptivePhotoNet Natural/Retrato INT8",
            repoId = "Phitran21/AdaptivePhotoNet-6M-ONNX",
            downloadUrl = "https://huggingface.co/Phitran21/AdaptivePhotoNet-6M-ONNX/resolve/main/adaptive_photo_mobile_int8_qdq.onnx",
            sha256 = "ebfd37c2e672e06782be31b80f4eec73f3a4772bcae5d435c208cb297d82a95d",
            sizeBytes = 6_640_886L,
            roleSummary = "Candidato de pesquisa: o card do modelo não informa licença dos pesos, e o dataset declara uso voltado principalmente à pesquisa. Bloqueado para redistribuição, bundle e download até comprovação de permissões.",
            isEssential = false,
            bundledOnly = true,
            format = NeuralModelFormat.ONNX,
        ),
        NeuralModelSpec(
            id = NeuralModelId.ZERO_DCE_FP16,
            title = "Zero-DCE++ Tonal FP16",
            repoId = "mlboydaisuke/zero-dce-litert",
            downloadUrl = "https://huggingface.co/mlboydaisuke/zero-dce-litert/resolve/main/zerodce_512_fp16.tflite",
            sha256 = "b440524026213a6e8c522232099ebb04ebb5b29c59ae90911df708e3208dbe0f",
            sizeBytes = 178_900L,
            roleSummary = "Recuperação de exposição e sombras em proxy 512p com 58 nós nativos em GPU.",
            isEssential = true,
            bundledOnly = true,
        ),
        NeuralModelSpec(
            id = NeuralModelId.VDSR_DETAIL_FP16,
            title = "Síntese de Textura PurePhoto 4x ONNX",
            repoId = "nous-camera/purephoto-span-4x-onnx",
            downloadUrl = "https://huggingface.co/nous-camera/purephoto-span-4x-onnx/resolve/main/purephoto_span_4x.onnx",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            sizeBytes = 0L,
            roleSummary = "Modelo ONNX de síntese de textura para recuperação de detalhes finos em resolução nativa. Substitui VDSR. Hash e tamanho ainda não medidos (placeholders).",
            isEssential = false,
            bundledOnly = true,
            format = NeuralModelFormat.ONNX,
        ),
        NeuralModelSpec(
            id = NeuralModelId.U2NET_MATTING_FP16,
            title = "U2-Net Segmentação de Sujeito FP16",
            repoId = "mlboydaisuke/U-2-Net-LiteRT",
            downloadUrl = "https://huggingface.co/mlboydaisuke/U-2-Net-LiteRT/resolve/main/u2net_fp16.tflite",
            sha256 = "dd338f190a538ca3de9792b20b7617038cd56f8e440f38ff25da5554f32b9df2",
            sizeBytes = 88_230_272L,
            roleSummary = "Máscara alfa contínua de corpo e cabelo para separar sujeito e fundo sem halos.",
            isEssential = true,
            bundledOnly = true,
        ),
        // Novos modelos da pipeline unificada (PH-02)
        NeuralModelSpec(
            id = NeuralModelId.IAT_EXPOSURE,
            title = "IAT Exposição ONNX",
            repoId = "nous-camera/iat-exposure-onnx",
            downloadUrl = "https://huggingface.co/nous-camera/iat-exposure-onnx/resolve/main/iat_exposure.onnx",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            sizeBytes = 0L,
            roleSummary = "Modelo IAT para correção automática de exposição em baixa resolução, aplicado via curvas tonais na resolução nativa. Hash e tamanho ainda não medidos (placeholders).",
            isEssential = false,
            bundledOnly = true,
            format = NeuralModelFormat.ONNX,
        ),
        NeuralModelSpec(
            id = NeuralModelId.ADAPTIVE_3DLUT,
            title = "LUT 3D Adaptativa por Imagem ONNX",
            repoId = "nous-camera/adaptive-3dlut-onnx",
            downloadUrl = "https://huggingface.co/nous-camera/adaptive-3dlut-onnx/resolve/main/adaptive_3dlut.onnx",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            sizeBytes = 0L,
            roleSummary = "LUT 3D gerada adaptativamente por imagem para mapeamento de cores local. Hash e tamanho ainda não medidos (placeholders).",
            isEssential = false,
            format = NeuralModelFormat.ONNX,
        ),
        NeuralModelSpec(
            id = NeuralModelId.DEPTH_ANYTHING_V2_SMALL,
            title = "Depth Anything V2 Pequeno ONNX",
            repoId = "onnx-community/depth-anything-v2-small",
            downloadUrl = "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_fp16.onnx",
            sha256 = "2df6223f206b5164e21f664ace61dabeb9bb6a49b8b5a3e00510b4807d0f5b04",
            sizeBytes = 49_642_442L,
            roleSummary = "Depth Anything V2 Small ONNX Apache-2.0, tensores float32, saída ampliada pelo runner a 384x384.",
            isEssential = true,
            bundledOnly = true,
            format = NeuralModelFormat.ONNX,
        ),
        NeuralModelSpec(
            id = NeuralModelId.HVI_CIDNET_GENERALIZATION,
            title = "HVI-CIDNet Generalization Noturno ONNX",
            repoId = "Fediory/HVI-CIDNet-Generalization",
            downloadUrl = "https://huggingface.co/Fediory/HVI-CIDNet-Generalization",
            sha256 = "448faa61764ef970f50c32ddf7f3ff6e501d471da5108b02346b8511ae9a38df",
            sizeBytes = 8_032_991L,
            roleSummary = "Restauracao noturna HVI em proxy proporcional com padding de borda por multiplos de 16, blend conservador e preservacao de altas-luzes, ceu e detalhes existentes.",
            isEssential = true,
            bundledOnly = true,
            format = NeuralModelFormat.ONNX,
            licenseSpdx = "MIT",
            attribution = "Copyright (c) 2024 Fediory Feng. Ver assets/models/HVI_CIDNET_ATTRIBUTION.md.",
            graphNodeCount = 2_953,
            inputShape = "float32 NCHW [batch, 3, height, width]",
            outputShape = "float32 NCHW [batch, 3, height, width]",
        ),
        NeuralModelSpec(
            id = NeuralModelId.REAL_ESRGAN_GENERAL_X4V3,
            title = "Real-ESRGAN General x4v3 local",
            repoId = "qualcomm/Real-ESRGAN-General-x4v3",
            downloadUrl = "https://huggingface.co/qualcomm/Real-ESRGAN-General-x4v3/resolve/fe119b62b7cb27c3fa5fd3d992122f8e5a3a52c4/Real-ESRGAN-General-x4v3.onnx",
            sha256 = "bea98dff749104082449888501454b85a05ace135c89249599caec7ef2dace23",
            sizeBytes = 4_872_481L,
            roleSummary = "Restauração local limitada a um recorte 128x128, selecionada apenas em baixa luz com ruído alto ou ruído claramente alto.",
            isEssential = false,
            bundledOnly = true,
            licenseSpdx = "BSD-3-Clause",
            attribution = "Qualcomm AI Hub Real-ESRGAN-General-x4v3, pesos BSD-3-Clause; implementação upstream xinntao/Real-ESRGAN.",
            format = NeuralModelFormat.ONNX,
            inputShape = "float32 NCHW [1,3,128,128]",
            outputShape = "float32 NCHW [1,3,512,512]",
        ),
        NeuralModelSpec(
            id = NeuralModelId.CODEFORMER_FP16,
            title = "CodeFormer FP16 TFLite",
            repoId = "nous-camera/codeformer-fp16-tflite",
            downloadUrl = "https://huggingface.co/nous-camera/codeformer-fp16-tflite/resolve/main/codeformer_fp16.tflite",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            sizeBytes = 0L,
            roleSummary = "Restauração facial leve para preservação de identidade e textura de pele. Hash e tamanho ainda não medidos (placeholders).",
            isEssential = false,
            bundledOnly = true,
            format = NeuralModelFormat.TFLITE,
        ),
        NeuralModelSpec(
            id = NeuralModelId.MOBILEFACENET_INT8,
            title = "MobileFaceNet INT8 TFLite",
            repoId = "nous-camera/mobilefacenet-int8-tflite",
            downloadUrl = "https://huggingface.co/nous-camera/mobilefacenet-int8-tflite/resolve/main/mobilefacenet_int8.tflite",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            sizeBytes = 0L,
            roleSummary = "Identidade facial leve para gate de proteção de retrato no QualityGate. Hash e tamanho ainda não medidos (placeholders).",
            isEssential = false,
            bundledOnly = true,
            format = NeuralModelFormat.TFLITE,
        ),
    )
    fun specFor(id: NeuralModelId): NeuralModelSpec =
        entries.first { it.id == id }
}
/**
 * Estado local de instalação e integridade de cada arquivo de modelo no armazenamento interno.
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
