package com.nous.camera.engine

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.pipeline.AutomaticEnhancementResult
import com.nous.camera.core.model.pipeline.AutomaticPhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.ProcessingStage
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.engine.decision.DecisionEngine
import com.nous.camera.engine.raw.RawBurstBitmapProcessor
import com.nous.camera.engine.raw.RawBurstCaptureController
import com.nous.camera.engine.raw.RawBurstProcessingContract
import com.nous.camera.engine.raw.RawCaptureSupport
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * End-to-end 4-stage computational photography orchestrator connecting
 * [ImageAnalyzer] -> [DecisionEngine] -> [EnhancementRouter] -> [QualityValidator].
 */
interface RawAwarePhotoEnhancementOrchestrator {
    suspend fun enhanceWithRaw(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload,
        onStageChanged: (ProcessingStage) -> Unit = {},
    ): EnhancementResult
}

class DefaultPhotoEnhancementOrchestrator(
    private val imageAnalyzer: ImageAnalyzer,
    private val decisionEngine: DecisionEngine,
    private val enhancementRouter: EnhancementRouter,
    private val qualityValidator: QualityValidator,
    private val rawBurstProcessor: RawBurstBitmapProcessor? = null,
) : PhotoEnhancementOrchestrator, RawAwarePhotoEnhancementOrchestrator,
    AutomaticPhotoEnhancementOrchestrator {

    override suspend fun enhance(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
    ): EnhancementResult = enhanceInternal(
        nativeOriginal,
        previewOriginal,
        onStageChanged,
        null,
        applyRecommendedAlpha = false,
        allowExperimentalBokeh = true,
    )

    override suspend fun enhanceAutomatically(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
    ): AutomaticEnhancementResult {
        val enhancement = enhanceInternal(
            nativeOriginal = nativeOriginal,
            previewOriginal = previewOriginal,
            onStageChanged = onStageChanged,
            rawCapturePayload = null,
            applyRecommendedAlpha = true,
            allowExperimentalBokeh = false,
        )
        val candidate = enhancement.nativeEnhanced
        val report = enhancement.qualityReport
        val score = if (report.passed) {
            runCatching { scoreAutomaticCandidate(nativeOriginal, candidate, enhancement.diagnosis) }
                .getOrDefault(AutomaticCandidateScore(changed = false, improvesObjective = false))
        } else {
            AutomaticCandidateScore(changed = false, improvesObjective = false)
        }
        val changed = score.changed
        val improvesObjective = score.improvesObjective
        val useCandidate = report.passed && changed && improvesObjective
        val selected = if (useCandidate) {
            candidate
        } else {
            nativeOriginal.copy(Bitmap.Config.ARGB_8888, false)
        }
        val selectedPreview = if (useCandidate) {
            enhancement.enhancedPreview
        } else {
            previewOriginal.copy(Bitmap.Config.ARGB_8888, false)
        }
        val selectedEnhancement = enhancement.copy(
            enhancedPreview = selectedPreview,
            nativeEnhanced = selected,
        )
        if (!useCandidate) {
            if (candidate !== nativeOriginal && !candidate.isRecycled) candidate.recycle()
            val rejectedPreview = enhancement.enhancedPreview
            if (rejectedPreview !== previewOriginal && rejectedPreview !== selectedPreview && !rejectedPreview.isRecycled) {
                rejectedPreview.recycle()
            }
        }
        return AutomaticEnhancementResult(
            enhancement = selectedEnhancement,
            selectedBitmap = selected,
            usedCandidate = useCandidate,
            selectionReason = when {
                !report.passed -> "Quality Gate rejeitou a candidata, JPEG preservado."
                !changed -> "A rota nao produziu mudanca material, JPEG preservado."
                !improvesObjective -> "A candidata nao superou o JPEG no objetivo fotometrico, JPEG preservado."
                else -> "Candidata validada pelo Quality Gate e selecionada."
            },
        )
    }

    override suspend fun enhanceWithRaw(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload,
        onStageChanged: (ProcessingStage) -> Unit,
    ): EnhancementResult = enhanceInternal(
        nativeOriginal,
        previewOriginal,
        onStageChanged,
        rawCapturePayload,
        applyRecommendedAlpha = false,
        allowExperimentalBokeh = true,
    )

    private suspend fun enhanceInternal(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload?,
        applyRecommendedAlpha: Boolean,
        allowExperimentalBokeh: Boolean,
    ): EnhancementResult = withContext(Dispatchers.Default) {
        val totalStartMs = SystemClock.elapsedRealtime()

        onStageChanged(ProcessingStage.ANALYZING)
        val jpegDiagnosis = imageAnalyzer.analyze(previewOriginal).copy(
            width = nativeOriginal.width,
            height = nativeOriginal.height,
            hasRawBurst = false,
        )

        var ownedRawBitmap: Bitmap? = null
        var ownedRawPreview: Bitmap? = null
        var routerOutput: com.nous.camera.core.model.pipeline.RouterOutput? = null
        var validation: com.nous.camera.core.model.pipeline.QualityValidationOutput? = null
        try {
            val rawResult = if (
                rawCapturePayload != null &&
                rawBurstProcessor != null &&
                RawCaptureSupport.isSceneEligible(jpegDiagnosis.sceneProfile) &&
                RawBurstProcessingContract.isEligible(
                    payload = rawCapturePayload,
                    jpegUri = rawCapturePayload.jpegUri,
                    jpegWidth = nativeOriginal.width,
                    jpegHeight = nativeOriginal.height,
                )
            ) {
                runCatching {
                    rawBurstProcessor.process(
                        jpegUri = rawCapturePayload.jpegUri,
                        jpegBitmap = nativeOriginal,
                        payload = rawCapturePayload,
                    )
                }.getOrNull()
            } else {
                null
            }

            val analyzedDiagnosis = if (rawResult != null) {
                ownedRawBitmap = rawResult.bitmap
                val rawPreview = Bitmap.createScaledBitmap(
                    rawResult.bitmap,
                    previewOriginal.width.coerceAtLeast(1),
                    previewOriginal.height.coerceAtLeast(1),
                    true,
                )
                ownedRawPreview = rawPreview
                val rawDiagnosis = imageAnalyzer.analyze(rawPreview).copy(
                    width = nativeOriginal.width,
                    height = nativeOriginal.height,
                    hasRawBurst = true,
                )
                if (RawCaptureSupport.isSceneEligible(rawDiagnosis.sceneProfile)) {
                    rawDiagnosis
                } else {
                    ownedRawBitmap.recycle()
                    ownedRawBitmap = null
                    jpegDiagnosis
                }
            } else {
                jpegDiagnosis
            }

            ownedRawPreview?.recycle()
            ownedRawPreview = null

            val plan = decisionEngine.restrictToAvailable(
                plan = decisionEngine.createPlan(
                    diagnosis = analyzedDiagnosis,
                    allowExperimentalBokeh = allowExperimentalBokeh,
                ),
                availableOperations = enhancementRouter.supportedOperations().let { supported ->
                    if (allowExperimentalBokeh) supported else supported - OperationType.OPTICAL_DEPTH_BOKEH
                },
            )

            onStageChanged(ProcessingStage.ENHANCING)
            val currentRouterOutput = enhancementRouter.process(
                nativeBitmap = ownedRawBitmap ?: nativeOriginal,
                diagnosis = analyzedDiagnosis,
                plan = plan,
            )
            routerOutput = currentRouterOutput

            onStageChanged(ProcessingStage.VALIDATING)
            val elapsedBeforeValidation = (SystemClock.elapsedRealtime() - totalStartMs).coerceAtLeast(1L)
            val activeAccelerator = listOfNotNull(
                rawResult?.acceleratorLabel?.takeIf { analyzedDiagnosis.hasRawBurst },
                currentRouterOutput.activeAccelerator,
            ).joinToString(" + ")
            val currentValidation = qualityValidator.validate(
                originalBitmap = nativeOriginal,
                candidateBitmap = currentRouterOutput.enhancedBitmap,
                diagnosis = analyzedDiagnosis,
                plan = plan,
                activeAccelerator = activeAccelerator,
                totalProcessingMs = elapsedBeforeValidation,
                applyRecommendedAlpha = applyRecommendedAlpha,
            )
            validation = currentValidation

            val enhancedPreview = if (plan.isAlreadyBalanced || plan.operations.isEmpty()) {
                previewOriginal.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(
                    currentValidation.validatedBitmap,
                    previewOriginal.width.coerceAtLeast(1),
                    previewOriginal.height.coerceAtLeast(1),
                    true,
                )
            }

            EnhancementResult(
                diagnosis = analyzedDiagnosis,
                plan = plan,
                qualityReport = currentValidation.report,
                originalPreview = previewOriginal,
                enhancedPreview = enhancedPreview,
                nativeOriginal = nativeOriginal,
                nativeEnhanced = currentValidation.validatedBitmap,
                executionTrace = currentRouterOutput.executionTrace,
            )
        } finally {
            ownedRawPreview?.let { if (!it.isRecycled) it.recycle() }
            ownedRawBitmap?.let { bitmap ->
                if (
                    bitmap !== routerOutput?.enhancedBitmap &&
                    bitmap !== validation?.validatedBitmap &&
                    !bitmap.isRecycled
                ) {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun scoreAutomaticCandidate(
        original: Bitmap,
        candidate: Bitmap,
        diagnosis: com.nous.camera.core.model.ImageDiagnosis,
    ): AutomaticCandidateScore {
        if (original.width != candidate.width || original.height != candidate.height) {
            return AutomaticCandidateScore(changed = false, improvesObjective = false)
        }
        val scale = minOf(1f, MAX_AUTOMATIC_SCORE_EDGE.toFloat() / maxOf(original.width, original.height))
        val proxyWidth = (original.width * scale).roundToInt().coerceAtLeast(1)
        val proxyHeight = (original.height * scale).roundToInt().coerceAtLeast(1)
        var originalProxy: Bitmap? = null
        var candidateProxy: Bitmap? = null
        try {
            originalProxy = if (proxyWidth == original.width && proxyHeight == original.height) {
                original
            } else {
                Bitmap.createScaledBitmap(original, proxyWidth, proxyHeight, true)
            }
            candidateProxy = if (proxyWidth == candidate.width && proxyHeight == candidate.height) {
                candidate
            } else {
                Bitmap.createScaledBitmap(candidate, proxyWidth, proxyHeight, true)
            }
            val originalPixels = bitmapPixels(checkNotNull(originalProxy))
            val candidatePixels = bitmapPixels(checkNotNull(candidateProxy))
            val changed = hasMaterialDifference(originalPixels, candidatePixels)
            val improvesObjective = changed && AutomaticCandidateScoring.isImprovement(
                originalArgb = originalPixels,
                candidateArgb = candidatePixels,
                width = proxyWidth,
                height = proxyHeight,
                diagnosis = diagnosis,
            )
            return AutomaticCandidateScore(changed, improvesObjective)
        } finally {
            originalProxy?.let { if (it !== original && !it.isRecycled) it.recycle() }
            candidateProxy?.let {
                if (it !== candidate && it !== originalProxy && !it.isRecycled) it.recycle()
            }
        }
    }
    private fun hasMaterialDifference(originalPixels: IntArray, candidatePixels: IntArray): Boolean {
        if (originalPixels.size != candidatePixels.size || originalPixels.isEmpty()) return false
        var changed = 0
        for (i in originalPixels.indices) {
            val o = originalPixels[i]
            val c = candidatePixels[i]
            val delta = abs(((o ushr 16) and 0xFF) - ((c ushr 16) and 0xFF)) +
                abs(((o ushr 8) and 0xFF) - ((c ushr 8) and 0xFF)) +
                abs((o and 0xFF) - (c and 0xFF))
            if (delta >= 3) changed++
        }
        return changed >= maxOf(1, originalPixels.size / 1000)
    }

    private fun bitmapPixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private data class AutomaticCandidateScore(val changed: Boolean, val improvesObjective: Boolean)

    private companion object {
        const val MAX_AUTOMATIC_SCORE_EDGE = 512
    }
    override fun blendForExport(
        original: Bitmap,
        enhanced: Bitmap,
        alpha: Float,
    ): Bitmap {
        val clampedAlpha = alpha.coerceIn(0f, 1.2f)
        if (clampedAlpha <= 0.001f) {
            return original.copy(Bitmap.Config.ARGB_8888, false)
        }
        if (abs(clampedAlpha - 1f) <= 0.001f) {
            return enhanced.copy(Bitmap.Config.ARGB_8888, false)
        }

        val width = enhanced.width
        val height = enhanced.height
        val alignedOrig = if (original.width == width && original.height == height) {
            original
        } else {
            Bitmap.createScaledBitmap(original, width, height, true)
        }

        return try {
            val total = width * height
            val origPixels = IntArray(total)
            val enhPixels = IntArray(total)
            alignedOrig.getPixels(origPixels, 0, width, 0, 0, width, height)
            enhanced.getPixels(enhPixels, 0, width, 0, 0, width, height)

            val outPixels = IntArray(total)
            for (i in 0 until total) {
                val op = origPixels[i]
                val ep = enhPixels[i]
                val a = ep ushr 24
                val or = (op ushr 16) and 0xFF
                val og = (op ushr 8) and 0xFF
                val ob = op and 0xFF

                val er = (ep ushr 16) and 0xFF
                val eg = (ep ushr 8) and 0xFF
                val eb = ep and 0xFF

                val r = (or + clampedAlpha * (er - or)).roundToInt().coerceIn(0, 255)
                val g = (og + clampedAlpha * (eg - og)).roundToInt().coerceIn(0, 255)
                val b = (ob + clampedAlpha * (eb - ob)).roundToInt().coerceIn(0, 255)
                outPixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }

            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(outPixels, 0, width, 0, 0, width, height)
            }
        } finally {
            if (alignedOrig !== original && !alignedOrig.isRecycled) {
                alignedOrig.recycle()
            }
        }
    }
}
