package com.nous.camera.core.model.pipeline

import android.graphics.Bitmap
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.QualityReport

interface ImageAnalyzer {
    suspend fun analyze(bitmap: Bitmap): ImageDiagnosis

    fun analyzeLiveFrame(
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
    ): LiveSceneHint

    suspend fun analyzeLiveFrameWithFaces(
        nv21Bytes: ByteArray,
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
        isFrontCamera: Boolean,
    ): LiveSceneHint = analyzeLiveFrame(lumaBytes, width, height, rotationDegrees)
}

data class RouterOutput(
    val enhancedBitmap: Bitmap,
    val activeAccelerator: String,
    val durationMs: Long,
    val executionTrace: List<OperationExecution> = emptyList(),
)

enum class OperationExecutionStatus { EXECUTED, SKIPPED, FAILED }

data class OperationExecution(
    val type: OperationType,
    val status: OperationExecutionStatus,
    val detail: String,
)

interface EnhancementRouter {
    suspend fun process(
        nativeBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
    ): RouterOutput

    /** Operations backed by a real local executor in this router instance. */
    fun supportedOperations(): Set<OperationType> = OperationType.entries.toSet()
}

data class QualityValidationOutput(
    val validatedBitmap: Bitmap,
    val report: QualityReport,
)

interface QualityValidator {
    suspend fun validate(
        originalBitmap: Bitmap,
        candidateBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        activeAccelerator: String,
        totalProcessingMs: Long,
        applyRecommendedAlpha: Boolean = false,
    ): QualityValidationOutput
}

enum class ProcessingStage(val stepIndex: Int, val totalSteps: Int, val label: String) {
    ANALYZING(1, 3, "1/3 Analisando exposição, contraste e rostos"),
    ENHANCING(2, 3, "2/3 Aplicando curvas tonais em resolução nativa"),
    VALIDATING(3, 3, "3/3 Verificando fidelidade e tons de pele"),
}

interface PhotoEnhancementOrchestrator {
    suspend fun enhance(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit = {},
    ): EnhancementResult

    fun blendForExport(
        original: Bitmap,
        enhanced: Bitmap,
        alpha: Float,
    ): Bitmap
}

data class AutomaticEnhancementResult(
    val enhancement: EnhancementResult,
    val selectedBitmap: Bitmap,
    val usedCandidate: Boolean,
    val selectionReason: String,
)

/** Opt-in path for capture, preserving the JPEG when the gate rejects a candidate. */
interface AutomaticPhotoEnhancementOrchestrator {
    suspend fun enhanceAutomatically(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit = {},
    ): AutomaticEnhancementResult
}
