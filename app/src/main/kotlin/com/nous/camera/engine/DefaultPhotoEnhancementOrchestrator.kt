package com.nous.camera.engine

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.SkippedOperation
import com.nous.camera.core.model.pipeline.AutomaticEnhancementResult
import com.nous.camera.core.model.pipeline.AutomaticPhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.ProcessingStage
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.engine.decision.DecisionEngine
import com.nous.camera.engine.generative.AutomaticDistractionRemoval
import com.nous.camera.engine.generative.RemovalCandidate
import com.nous.camera.engine.raw.RawBurstBitmapProcessor
import com.nous.camera.engine.raw.RawBurstCaptureController
import com.nous.camera.engine.raw.RawBurstProcessingContract
import com.nous.camera.engine.raw.RawCaptureSupport
import com.nous.camera.engine.restoration.LocalImageRestoration
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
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
    private val distractionRemoval: AutomaticDistractionRemoval? = null,
    private val localImageRestoration: LocalImageRestoration? = null,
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
            deferAutomaticCleanup = true,
        )
        val optionalCandidates = runAutomaticOptionalCandidates(enhancement, nativeOriginal, previewOriginal)
        val evaluations = optionalCandidates.evaluations.toMutableList()
        val baseline = enhancement.nativeEnhanced
        val baselineEvaluation = evaluateAutomaticCandidate(
            kind = AutomaticCandidateKind.TONAL,
            original = nativeOriginal,
            candidate = baseline,
            diagnosis = enhancement.diagnosis,
            qualityPassed = enhancement.qualityReport.passed,
            rejectionReason = when {
                !enhancement.qualityReport.passed -> "Quality Gate reprovou a candidata tonal."
                else -> "A candidata tonal nao melhorou o objetivo fotometrico."
            },
        )
        evaluations += baselineEvaluation
        val selection = AutomaticCandidateSelector.select(evaluations)
        val selectedKind = selection.selected?.kind
        val selected = when (selectedKind) {
            AutomaticCandidateKind.TONAL -> baseline
            AutomaticCandidateKind.RESTORATION,
            AutomaticCandidateKind.CLEANUP -> optionalCandidates.bitmaps.getValue(checkNotNull(selectedKind))
            null -> nativeOriginal
        }
        val useCandidate = selectedKind != null
        val selectedPreview = if (useCandidate && selected === baseline) {
            enhancement.enhancedPreview
        } else if (useCandidate) {
            Bitmap.createScaledBitmap(selected, previewOriginal.width.coerceAtLeast(1), previewOriginal.height.coerceAtLeast(1), true)
        } else {
            previewOriginal.copy(Bitmap.Config.ARGB_8888, false)
        }
        val candidateNotes = optionalCandidates.reasons + selection.reason
        val selectedReport = if (selected === baseline) {
            enhancement.qualityReport
        } else {
            selectedKind?.let { optionalCandidates.reports[it] } ?: enhancement.qualityReport
        }
        val selectedEnhancement = enhancement.copy(
            enhancedPreview = selectedPreview,
            nativeEnhanced = selected,
            qualityReport = selectedReport.copy(
                adjustmentNotes = selectedReport.adjustmentNotes + candidateNotes,
            ),
        )
        if (selected !== baseline && baseline !== nativeOriginal && !baseline.isRecycled) baseline.recycle()
        optionalCandidates.bitmaps.forEach { (kind, bitmap) ->
            if (kind != selectedKind && bitmap !== nativeOriginal && bitmap !== baseline && !bitmap.isRecycled) bitmap.recycle()
        }
        val rejectedPreview = enhancement.enhancedPreview
        if (rejectedPreview !== previewOriginal && rejectedPreview !== selectedPreview && !rejectedPreview.isRecycled) {
            rejectedPreview.recycle()
        }
        return AutomaticEnhancementResult(
            enhancement = selectedEnhancement,
            selectedBitmap = selected,
            usedCandidate = useCandidate,
            selectionReason = selection.reason,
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
        deferAutomaticCleanup: Boolean = false,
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

            val planned = decisionEngine.restrictToAvailable(
                plan = decisionEngine.createPlan(
                    diagnosis = analyzedDiagnosis,
                    allowExperimentalBokeh = allowExperimentalBokeh,
                ),
                availableOperations = enhancementRouter.supportedOperations().let { supported ->
                    if (allowExperimentalBokeh) supported else supported - OperationType.OPTICAL_DEPTH_BOKEH
                },
            )
            val plan = if (deferAutomaticCleanup) deferCleanupCandidate(planned) else planned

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
            return AutomaticCandidateScore(changed = false, improvesObjective = false, objectiveScore = Float.NaN)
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
            val objectiveScore = AutomaticCandidateScoring.objectiveScore(
                originalArgb = originalPixels,
                candidateArgb = candidatePixels,
                width = proxyWidth,
                height = proxyHeight,
                diagnosis = diagnosis,
            ) ?: Float.NaN
            return AutomaticCandidateScore(changed, improvesObjective, objectiveScore)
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

    private data class AutomaticCandidateScore(
        val changed: Boolean,
        val improvesObjective: Boolean,
        val objectiveScore: Float,
    )

    private fun evaluateAutomaticCandidate(
        kind: AutomaticCandidateKind,
        original: Bitmap,
        candidate: Bitmap,
        diagnosis: com.nous.camera.core.model.ImageDiagnosis,
        qualityPassed: Boolean,
        rejectionReason: String,
        materiallyChangedOverride: Boolean? = null,
        improvesObjectiveOverride: Boolean? = null,
        objectiveScoreOverride: Float? = null,
    ): AutomaticCandidateEvaluation {
        if (!qualityPassed) {
            return AutomaticCandidateEvaluation(kind, false, false, false, Float.NaN, rejectionReason)
        }
        val score = runCatching { scoreAutomaticCandidate(original, candidate, diagnosis) }
            .getOrDefault(AutomaticCandidateScore(false, false, Float.NaN))
        return AutomaticCandidateEvaluation(
            kind = kind,
            materiallyChanged = materiallyChangedOverride ?: score.changed,
            qualityPassed = true,
            improvesObjective = improvesObjectiveOverride ?: score.improvesObjective,
            objectiveScore = objectiveScoreOverride ?: score.objectiveScore,
            rejectionReason = when {
                !(materiallyChangedOverride ?: score.changed) -> "a rota nao produziu mudanca material."
                !(improvesObjectiveOverride ?: score.improvesObjective) -> "a candidata nao melhorou o objetivo fotometrico."
                else -> null
            },
        )
    }

    private suspend fun runAutomaticOptionalCandidates(
        enhancement: EnhancementResult,
        original: Bitmap,
        previewOriginal: Bitmap,
    ): OptionalCandidates = withContext(Dispatchers.Default) {
        val evaluations = mutableListOf<AutomaticCandidateEvaluation>()
        val bitmaps = mutableMapOf<AutomaticCandidateKind, Bitmap>()
        val reports = mutableMapOf<AutomaticCandidateKind, com.nous.camera.core.model.QualityReport>()
        val reasons = mutableListOf<String>()
        val diagnosis = enhancement.diagnosis
        val baseline = enhancement.nativeEnhanced
        val candidateSource = if (enhancement.qualityReport.passed) baseline else original

        val restoration = localImageRestoration
        if (restoration == null) {
            reasons += "Restauração local indisponível, o modelo compatível não foi configurado."
        } else if (shouldTryLocalRestoration(diagnosis)) {
            val restored = try {
                restoration.restore(candidateSource, AutomaticRestorationPolicy.strength(diagnosis))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
            if (restored == null) {
                reasons += "Restauração dispensada, o modelo não encontrou região segura ou não estava disponível."
            } else {
                reasons += "Restauração executada: ${restored.modelId}, região ${restored.region.left},${restored.region.top} a ${restored.region.right},${restored.region.bottom}, força ${restored.appliedStrength}, ${restored.inferenceMillis} ms."
                validateOptionalCandidate(
                    kind = AutomaticCandidateKind.RESTORATION,
                    candidateBitmap = restored.bitmap,
                    modelLabel = restored.modelId,
                    extraProcessingMs = restored.inferenceMillis,
                    enhancement = enhancement,
                    original = original,
                    evaluations = evaluations,
                    bitmaps = bitmaps,
                    reports = reports,
                    reasons = reasons,
                )
            }
        } else {
            reasons += "Restauração dispensada, diagnóstico sem baixa luz acidental e ruído alto simultâneos."
        }

        val remover = distractionRemoval
        if (remover == null) {
            reasons += "Limpeza dispensada, o executor local não está disponível."
        } else {
            val maskSize = AutomaticRemovalGeometry.resolveMaskSize(
                diagnosis = diagnosis,
                previewWidth = previewOriginal.width,
                previewHeight = previewOriginal.height,
            )
            if (maskSize == null) {
                reasons += "Limpeza dispensada, a geometria da máscara do analisador não pôde ser confirmada."
            } else {
                val proposalDiagnosis = diagnosis.copy(width = maskSize.first, height = maskSize.second)
                val proposal = try {
                    remover.propose(candidateSource, proposalDiagnosis)
                } catch (_: Throwable) {
                    null
                }
                if (proposal == null) {
                    reasons += "Limpeza dispensada, nenhuma distração periférica confiável foi encontrada."
                } else {
                    val cleanupStartMs = SystemClock.elapsedRealtime()
                    val cleaned = try {
                        remover.apply(candidateSource, proposal)
                    } catch (_: Throwable) {
                        null
                    }
                    if (cleaned == null) {
                        reasons += "Limpeza dispensada, inferência local ou composição da máscara falhou."
                    } else if (!preservesPixelsOutside(cleaned, candidateSource, proposal)) {
                        if (cleaned !== candidateSource && !cleaned.isRecycled) cleaned.recycle()
                        reasons += "Limpeza rejeitada, pixels fora da máscara proposta foram alterados."
                    } else {
                        val localGain = localRemovalImprovement(candidateSource, cleaned, proposal)
                        if (localGain == null) {
                            if (cleaned !== candidateSource && !cleaned.isRecycled) cleaned.recycle()
                            reasons += "Limpeza rejeitada, a máscara não reduziu a diferença local nem preservou a borda."
                        } else {
                            val baselineScore = scoreAutomaticCandidate(original, candidateSource, diagnosis).objectiveScore
                            reasons += "Limpeza executada, MI-GAN local, coerência local +${(localGain * 100f).toInt()}%."
                            validateOptionalCandidate(
                                kind = AutomaticCandidateKind.CLEANUP,
                                candidateBitmap = cleaned,
                                modelLabel = "MI-GAN local",
                                extraProcessingMs = (SystemClock.elapsedRealtime() - cleanupStartMs).coerceAtLeast(1L),
                                enhancement = enhancement,
                                original = original,
                                evaluations = evaluations,
                                bitmaps = bitmaps,
                                reports = reports,
                                reasons = reasons,
                                materiallyChangedOverride = true,
                                improvesObjectiveOverride = true,
                                objectiveScoreOverride = baselineScore + localGain * CLEANUP_LOCAL_RANK_WEIGHT,
                            )
                        }
                    }
                }
            }
        }
        OptionalCandidates(evaluations, bitmaps, reports, reasons)
    }

    private suspend fun validateOptionalCandidate(
        kind: AutomaticCandidateKind,
        candidateBitmap: Bitmap,
        modelLabel: String,
        enhancement: EnhancementResult,
        original: Bitmap,
        evaluations: MutableList<AutomaticCandidateEvaluation>,
        bitmaps: MutableMap<AutomaticCandidateKind, Bitmap>,
        reports: MutableMap<AutomaticCandidateKind, com.nous.camera.core.model.QualityReport>,
        reasons: MutableList<String>,
        extraProcessingMs: Long = 0L,
        materiallyChangedOverride: Boolean? = null,
        improvesObjectiveOverride: Boolean? = null,
        objectiveScoreOverride: Float? = null,
    ) {
        if (candidateBitmap.width != original.width || candidateBitmap.height != original.height) {
            if (candidateBitmap !== original && !candidateBitmap.isRecycled) candidateBitmap.recycle()
            evaluations += AutomaticCandidateEvaluation(kind, false, false, false, Float.NaN, "dimensões diferentes da origem.")
            reasons += "${kind.displayName} rejeitada, as dimensões não correspondem à origem."
            return
        }
        val startMs = SystemClock.elapsedRealtime()
        val validation = try {
            qualityValidator.validate(
                originalBitmap = original,
                candidateBitmap = candidateBitmap,
                diagnosis = enhancement.diagnosis,
                plan = enhancement.plan,
                activeAccelerator = modelLabel,
                totalProcessingMs = (enhancement.qualityReport.totalProcessingMs +
                    extraProcessingMs + SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L),
                applyRecommendedAlpha = true,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (validation == null) {
            if (candidateBitmap !== original && !candidateBitmap.isRecycled) candidateBitmap.recycle()
            evaluations += AutomaticCandidateEvaluation(kind, false, false, false, Float.NaN, "Quality Gate lançou erro.")
            reasons += "${kind.displayName} rejeitada, Quality Gate não concluiu a validação."
            return
        }
        val validated = validation.validatedBitmap
        if (validated !== candidateBitmap && candidateBitmap !== original && !candidateBitmap.isRecycled) candidateBitmap.recycle()
        val evaluation = evaluateAutomaticCandidate(
            kind = kind,
            original = original,
            candidate = validated,
            diagnosis = enhancement.diagnosis,
            qualityPassed = validation.report.passed,
            rejectionReason = "Quality Gate rejeitou a candidata.",
            materiallyChangedOverride = materiallyChangedOverride,
            improvesObjectiveOverride = improvesObjectiveOverride,
            objectiveScoreOverride = objectiveScoreOverride,
        )
        evaluations += evaluation
        if (evaluation.materiallyChanged && evaluation.qualityPassed && evaluation.improvesObjective) {
            bitmaps[kind] = validated
            reports[kind] = validation.report
        } else {
            if (validated !== original && !validated.isRecycled) validated.recycle()
            reasons += "${kind.displayName} rejeitada, ${evaluation.rejectionReason ?: "sem ganho comprovado."}"
        }
    }

    private fun shouldTryLocalRestoration(diagnosis: com.nous.camera.core.model.ImageDiagnosis): Boolean {
        return AutomaticRestorationPolicy.shouldTry(diagnosis)
    }

    private fun preservesPixelsOutside(
        candidate: Bitmap,
        source: Bitmap,
        proposal: RemovalCandidate,
    ): Boolean {
        if (candidate.width != source.width || candidate.height != source.height) return false
        if (proposal.mask.size != proposal.maskWidth * proposal.maskHeight) return false
        val sourceRow = IntArray(source.width)
        val candidateRow = IntArray(source.width)
        for (y in 0 until source.height) {
            source.getPixels(sourceRow, 0, source.width, 0, y, source.width, 1)
            candidate.getPixels(candidateRow, 0, source.width, 0, y, source.width, 1)
            for (x in 0 until source.width) {
                val maskX = (x.toFloat() / source.width * proposal.maskWidth).toInt().coerceIn(0, proposal.maskWidth - 1)
                val maskY = (y.toFloat() / source.height * proposal.maskHeight).toInt().coerceIn(0, proposal.maskHeight - 1)
                val outsideFillMask = proposal.mask[maskY * proposal.maskWidth + maskX].toInt() != 0
                if (outsideFillMask && sourceRow[x] != candidateRow[x]) return false
            }
        }
        return true
    }

    private fun localRemovalImprovement(
        source: Bitmap,
        candidate: Bitmap,
        proposal: RemovalCandidate,
    ): Float? {
        if (source.width != candidate.width || source.height != candidate.height) return null
        val scale = minOf(1f, MAX_AUTOMATIC_SCORE_EDGE.toFloat() / maxOf(source.width, source.height))
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        var sourceProxy: Bitmap? = null
        var candidateProxy: Bitmap? = null
        try {
            sourceProxy = if (width == source.width && height == source.height) source else Bitmap.createScaledBitmap(source, width, height, true)
            candidateProxy = if (width == candidate.width && height == candidate.height) candidate else Bitmap.createScaledBitmap(candidate, width, height, true)
            return LocalRemovalScoring.improvement(
                sourceArgb = bitmapPixels(checkNotNull(sourceProxy)),
                candidateArgb = bitmapPixels(checkNotNull(candidateProxy)),
                width = width,
                height = height,
                proposal = proposal,
            )
        } finally {
            sourceProxy?.let { if (it !== source && !it.isRecycled) it.recycle() }
            candidateProxy?.let { if (it !== candidate && it !== sourceProxy && !it.isRecycled) it.recycle() }
        }
    }

    private fun deferCleanupCandidate(plan: com.nous.camera.core.model.EnhancementPlan): com.nous.camera.core.model.EnhancementPlan {
        val cleanup = plan.operations.firstOrNull { it.type == OperationType.GENERATIVE_TEXTURE_SYNTHESIS } ?: return plan
        return plan.copy(
            operations = plan.operations.filterNot { it.type == OperationType.GENERATIVE_TEXTURE_SYNTHESIS },
            skipped = plan.skipped + SkippedOperation(cleanup.type, AUTOMATIC_CLEANUP_DEFER_REASON),
        )
    }

    private data class OptionalCandidates(
        val evaluations: List<AutomaticCandidateEvaluation>,
        val bitmaps: Map<AutomaticCandidateKind, Bitmap>,
        val reports: Map<AutomaticCandidateKind, com.nous.camera.core.model.QualityReport>,
        val reasons: List<String>,
    )

    private val AutomaticCandidateKind.displayName: String
        get() = when (this) {
            AutomaticCandidateKind.TONAL -> "Candidata tonal"
            AutomaticCandidateKind.RESTORATION -> "Restauração"
            AutomaticCandidateKind.CLEANUP -> "Limpeza"
        }

    private companion object {
        const val MAX_AUTOMATIC_SCORE_EDGE = 512
        const val CLEANUP_LOCAL_RANK_WEIGHT = 0.04f
        const val AUTOMATIC_CLEANUP_DEFER_REASON = "Avaliação automática como candidata de limpeza independente."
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
