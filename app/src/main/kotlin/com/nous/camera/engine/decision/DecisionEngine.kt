package com.nous.camera.engine.decision

import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SkippedOperation
import com.nous.camera.core.model.SubjectMask
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Calibratable thresholds for the deterministic [DecisionEngine] under NOUS Photonic 2.0.
 */
data class DecisionCalibrationConfig(
    // Balanced-scene detection (unchanged semantics).
    val balancedMinMeanLuminance: Float = 0.46f,
    val balancedMaxMeanLuminance: Float = 0.64f,
    val balancedMinContrastSpan: Float = 0.66f,
    val balancedMinMidtoneStdDev: Float = 0.20f,
    val balancedMaxShadowClipRatio: Float = 0.04f,
    val balancedMaxHighlightClipRatio: Float = 0.015f,
    val balancedMinSaturationMean: Float = 0.31f,
    val balancedMaxSaturationMean: Float = 0.52f,
    val balancedMaxLabA: Float = 4.0f,
    val balancedMaxLabB: Float = 5.0f,
    val balancedMinSharpness: Float = 0.018f,
    val balancedMinFaceLuminance: Float = 0.42f,
    val balancedMaxBacklitGap: Float = 0.18f,
    // Exposure / CCM recovery.
    val underexposedMinMeanLuminance: Float = 0.42f,
    val underexposedMaxShadowClipRatio: Float = 0.12f,
    val overexposedMinHighlightClipRatio: Float = 0.03f,
    val overexposedMinMeanLuminance: Float = 0.72f,
    val backlitProtectedBackgroundMinLuminance: Float = 0.44f,
    val underlitFaceThreshold: Float = 0.45f,
    val backlitFaceMaxLuminance: Float = 0.52f,
    val backlitDeltaThreshold: Float = 0.16f,
    val underlitSubjectMaskThreshold: Float = 0.42f,
    // White balance.
    val wbTriggerLabA: Float = 5.5f,
    val wbTriggerLabB: Float = 7.0f,
    // Local contrast (LAB CLAHE).
    val claheMaxContrastSpan: Float = 0.48f,
    val claheMaxMidtoneStdDev: Float = 0.16f,
    val claheMidContrastSpan: Float = 0.56f,
    val claheLowLumaThreshold: Float = 0.46f,
    // Tonal S curve.
    val sCurveMaxContrastSpan: Float = 0.72f,
    val sCurveMaxMidtoneStdDev: Float = 0.20f,
    val sCurveMinHighlightClip: Float = 0.02f,
    val sCurveMinShadowClip: Float = 0.04f,
    // Vibrance.
    val vibranceMaxSaturationMean: Float = 0.36f,
    // Denoise / sharpen.
    val highNoiseThreshold: Float = 0.020f,
    val moderateNoiseThreshold: Float = 0.011f,
    // ---- NOUS Photonic 2.0 thresholds (new rules) ----
    val textureSharpnessThreshold: Float = 0.018f,
    val textureNoiseThreshold: Float = 0.011f,
    val faceMinRelativeArea: Float = 0.015f,
    val faceMinSharpnessThreshold: Float = 0.015f,
    val faceMaxNoiseThreshold: Float = 0.020f,
    val depthSeparationThreshold: Float = 0.28f,
    val lowKeyNightFaceStrength: Float = 0.25f,
    val lowKeyNightTextureStrength: Float = 0.30f,
    val nightResidualNoiseThreshold: Float = 0.008f,
)

/**
 * Pure Kotlin deterministic rule engine for NOUS Photonic 2.0.
 * Selects only warranted photographic steps and emits a full audit trail.
 * No Android Framework dependencies - runs on local JVM tests.
 */
class DecisionEngine(
    private val config: DecisionCalibrationConfig = DecisionCalibrationConfig(),
    private val nightRestorationAvailable: () -> Boolean = { false },
) {
    /** Removes plan entries that have no real local executor in the active router. */
    fun restrictToAvailable(
        plan: EnhancementPlan,
        availableOperations: Set<OperationType>,
    ): EnhancementPlan {
        val unavailable = plan.operations.filterNot { it.type in availableOperations }
        if (unavailable.isEmpty()) return plan
        val moved = unavailable.map {
            SkippedOperation(it.type, "Executor ou peso local indisponivel, etapa nao planejada para execucao.")
        }
        return plan.copy(
            operations = plan.operations.filter { it.type in availableOperations },
            skipped = (plan.skipped + moved).distinctBy { it.type },
        )
    }

    fun createPlan(
        diagnosis: ImageDiagnosis,
        allowExperimentalBokeh: Boolean = true,
    ): EnhancementPlan {
        val operations = mutableListOf<PlannedOperation>()
        val skipped = mutableListOf<SkippedOperation>()

        if (diagnosis.isNightScene && !diagnosis.isIntentionalLowKeyNight) {
            addRawBurstOperationIfAvailable(diagnosis, operations)
            return createNightScenePlan(diagnosis, operations, skipped)
        }

        if (isAlreadyBalanced(diagnosis) && !diagnosis.hasRawBurst) {
            skipped += allSkipped("Fotografia já equilibrada em exposição, contraste e cor.")
            return EnhancementPlan(
                sceneProfile = diagnosis.sceneProfile,
                summaryLabel = "Luz e cor equilibradas: fotografia preservada intacta",
                isAlreadyBalanced = true,
                operations = emptyList(),
                skipped = skipped,
            )
        }

        if (diagnosis.isIntentionalLowKeyNight) {
            addRawBurstOperationIfAvailable(diagnosis, operations)
            return createLowKeyNightPlan(diagnosis, operations, skipped)
        }

        // ---- NOUS Photonic 2.0 activation rules ----

        addRawBurstOperationIfAvailable(diagnosis, operations)

        // 1. EXPOSURE_AND_CCM_RECOVERY (recuperação de exposição e matriz de cor)
        val minFace = diagnosis.minFaceLuminance
        val backlitGap = if (minFace != null) diagnosis.backgroundLuminance - minFace else 0f
        val isBacklitPortrait = minFace != null &&
            backlitGap > config.backlitDeltaThreshold &&
            minFace < config.backlitFaceMaxLuminance
        val mask = diagnosis.subjectMask
        val hasValidSubjectMask = mask != null && mask.coverageRatio in 0.04f..0.75f
        val maskBacklitGap = if (hasValidSubjectMask) {
            mask!!.backgroundLuminance - mask.subjectLuminance
        } else {
            0f
        }
        val isBacklitSubjectMask = hasValidSubjectMask &&
            maskBacklitGap > config.backlitDeltaThreshold &&
            mask!!.subjectLuminance < config.backlitFaceMaxLuminance

        val underexposed = diagnosis.meanLuminance < config.underexposedMinMeanLuminance ||
            diagnosis.shadowClipRatio > config.underexposedMaxShadowClipRatio
        val overexposed = diagnosis.highlightClipRatio >= config.overexposedMinHighlightClipRatio ||
            diagnosis.meanLuminance > config.overexposedMinMeanLuminance
        val hasBrightBacklitBackground = (isBacklitPortrait || isBacklitSubjectMask) &&
            diagnosis.backgroundLuminance >= config.backlitProtectedBackgroundMinLuminance &&
            !overexposed
        val needsGlobalExposure = (underexposed || overexposed) && !hasBrightBacklitBackground
        if (needsGlobalExposure) {
            val strength = if (underexposed) {
                val deficit = (0.46f - diagnosis.meanLuminance).coerceAtLeast(0.05f)
                val shadowBoost = diagnosis.shadowClipRatio * 0.35f
                ((deficit / 0.32f) + shadowBoost).coerceIn(0.20f, 0.92f)
            } else {
                val excess = max(
                    (diagnosis.highlightClipRatio - 0.02f) / 0.14f,
                    (diagnosis.meanLuminance - 0.68f) / 0.24f,
                )
                excess.coerceIn(0.22f, 0.85f)
            }
            operations += PlannedOperation(
                type = OperationType.EXPOSURE_AND_CCM_RECOVERY,
                strength = strength,
                rationale = if (underexposed) {
                    "Recupera sombras e exposicao media (${formatPercent(diagnosis.meanLuminance)}) com mapa de curvas em resolucao nativa."
                } else {
                    "Suaviza altas-luzes intensas (${formatPercent(diagnosis.highlightClipRatio)} em corte) mantendo detalhe tonal."
                },
            )
        } else {
            skipped += SkippedOperation(
                OperationType.EXPOSURE_AND_CCM_RECOVERY,
                if (hasBrightBacklitBackground) {
                    "Fundo ja bem exposto em contraluz; recuperacao global evitada para nao estourar o fundo."
                } else {
                    "Exposicao global dentro da faixa saudavel."
                },
            )
        }

        // 2. ADAPTIVE_PHOTO_RETOUCH (revelacao parametrica base)
        // Applied as a base layer when the scene is not already balanced and not low-key night.
        val baseStrength = computeBaseRetouchStrength(diagnosis)
        operations += PlannedOperation(
            type = OperationType.ADAPTIVE_PHOTO_RETOUCH,
            strength = baseStrength,
            rationale = "Revelacao parametrica base aplicada em resolucao nativa, ajustando exposicao, tom e cor de forma adaptativa.",
        )

        // 3. MASKED_3D_LUT_GRADING (color grading diferenciado por mascara)
        val needsLutGrading = abs(diagnosis.labMeanA) >= config.wbTriggerLabA ||
            abs(diagnosis.labMeanB) >= config.wbTriggerLabB ||
            diagnosis.saturationMean < config.vibranceMaxSaturationMean
        if (needsLutGrading) {
            val strength = max(
                abs(diagnosis.labMeanA) / 18f,
                abs(diagnosis.labMeanB) / 24f,
            ).coerceIn(0.20f, 0.85f)
            operations += PlannedOperation(
                type = OperationType.MASKED_3D_LUT_GRADING,
                strength = strength,
                rationale = "Gradacao 3D LUT diferenciada por mascara semântica, alinhando tons de pele e cor da cena.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.MASKED_3D_LUT_GRADING,
                "Dominancia cromatica e saturacao dentro da tolerancia natural; gradacao por mascara dispensada.",
            )
        }

        // 4. PORTRAIT_RELIGHT_AND_FILL (preenchimento direcional 3D e equilíbrio de subtom)
        val needsFaceFill = minFace != null && (
            minFace < config.underlitFaceThreshold ||
                (backlitGap > config.backlitDeltaThreshold && minFace < config.backlitFaceMaxLuminance)
        )
        val needsSubjectMaskFill = hasValidSubjectMask && (
            maskBacklitGap > config.backlitDeltaThreshold ||
                mask!!.subjectLuminance < config.underlitSubjectMaskThreshold
        )
        if (needsFaceFill || needsSubjectMaskFill) {
            val faceStrength = if (needsFaceFill && minFace != null) {
                val faceDeficit = ((0.48f - minFace) / 0.30f).coerceAtLeast(0f)
                val backlightWeight = ((backlitGap - 0.14f) / 0.35f).coerceAtLeast(0f)
                max(faceDeficit, backlightWeight * 0.9f)
            } else {
                0f
            }
            val maskStrength = if (needsSubjectMaskFill && mask != null) {
                val subjectDeficit = ((0.45f - mask.subjectLuminance) / 0.30f).coerceAtLeast(0f)
                val maskBacklightWeight = ((maskBacklitGap - 0.14f) / 0.35f).coerceAtLeast(0f)
                max(subjectDeficit, maskBacklightWeight * 0.9f)
            } else {
                0f
            }
            val strength = max(faceStrength, maskStrength).coerceIn(0.22f, 0.90f)
            operations += PlannedOperation(
                type = OperationType.PORTRAIT_RELIGHT_AND_FILL,
                strength = strength,
                rationale = "Preenchimento direcional 3D e equilíbrio de subtom na mascara de pele/sujeito, preservando o tom natural.",
            )
        } else {
            val reason = when {
                diagnosis.faces.isEmpty() && !hasValidSubjectMask ->
                    "Nenhum rosto ou sujeito destacado detectado na cena."
                diagnosis.faces.isNotEmpty() ->
                    "Rostos detectados ja apresentam luminancia adequada."
                else ->
                    "Sujeito segmentado ja apresenta exposicao adequada frente ao fundo."
            }
            skipped += SkippedOperation(OperationType.PORTRAIT_RELIGHT_AND_FILL, reason)
        }

        // 5. GENERATIVE_TEXTURE_SYNTHESIS (síntese de microtextura e limpeza de ruído)
        val textureFromSharpness = diagnosis.sharpnessScore < config.textureSharpnessThreshold
        val textureFromNoise = diagnosis.noiseEstimate > config.textureNoiseThreshold
        val textureStrength = when {
            textureFromSharpness && textureFromNoise ->
                max(
                    clamp((config.textureSharpnessThreshold - diagnosis.sharpnessScore) / config.textureSharpnessThreshold, 0.3f, 0.9f),
                    clamp((diagnosis.noiseEstimate - config.textureNoiseThreshold) / 0.02f, 0.3f, 0.9f),
                )
            textureFromSharpness ->
                clamp((config.textureSharpnessThreshold - diagnosis.sharpnessScore) / config.textureSharpnessThreshold, 0.3f, 0.9f)
            textureFromNoise ->
                clamp((diagnosis.noiseEstimate - config.textureNoiseThreshold) / 0.02f, 0.3f, 0.9f)
            else -> 0f
        }
        if (textureStrength > 0f) {
            operations += PlannedOperation(
                type = OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
                strength = textureStrength,
                rationale = "Síntese de microtextura e limpeza de ruido em tiles para recuperar detalhe perdida ou granulacao excessiva.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
                "Nitidez e ruido dentro da faixa saudavel; síntese de textura nao necessaria.",
            )
        }

        // 6. FACE_DETAIL_RESTORATION (restauração facial de alta frequência)
        val eligibleFace = diagnosis.faces.firstOrNull { face ->
            val area = face.boundsNormalized.width * face.boundsNormalized.height
            area >= config.faceMinRelativeArea &&
                (diagnosis.faceSharpnessScore < config.faceMinSharpnessThreshold ||
                    diagnosis.faceNoiseEstimate > config.faceMaxNoiseThreshold)
        }
        if (eligibleFace != null) {
            val faceStrength = when {
                diagnosis.faceSharpnessScore < config.faceMinSharpnessThreshold &&
                diagnosis.faceNoiseEstimate > config.faceMaxNoiseThreshold -> 0.80f
                diagnosis.faceSharpnessScore < config.faceMinSharpnessThreshold -> 0.65f
                else -> 0.50f
            }
            operations += PlannedOperation(
                type = OperationType.FACE_DETAIL_RESTORATION,
                strength = faceStrength,
                rationale = "Restauracao de alta frequencia nos recortes de rosto que precisarem, com intensidade reduzida.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.FACE_DETAIL_RESTORATION,
                if (diagnosis.faces.isEmpty()) {
                    "Nenhum rosto detectado para restauração facial."
                } else {
                    "Rosto ja nítido e limpo: restauração facial dispensada."
                },
            )
        }

        // 7. FREQUENCY_SEPARATION_FUSION (ancoragem geometrica de baixa frequencia + injeção seletiva de alta frequencia)
        val needsFreqFusion = diagnosis.contrastSpan < config.claheMidContrastSpan ||
            diagnosis.sharpnessScore < config.balancedMinSharpness
        if (needsFreqFusion) {
            val strength = ((config.claheMidContrastSpan - diagnosis.contrastSpan) / 0.34f).coerceIn(0.22f, 0.75f)
            operations += PlannedOperation(
                type = OperationType.FREQUENCY_SEPARATION_FUSION,
                strength = strength,
                rationale = "Ancoração geometrica de baixa frequencia com injeção seletiva de alta frequencia para preservar textura.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.FREQUENCY_SEPARATION_FUSION,
                "Contraste e nitidez ja estao equilibrados; fusao de frequencias dispensada.",
            )
        }

        // 8. OPTICAL_DEPTH_BOKEH (desfoque optico progressivo guiado por DepthMap e SubjectMask)
        val hasSubjectDepth = diagnosis.hasDepthMap() &&
            diagnosis.depthSeparationScore >= config.depthSeparationThreshold &&
            diagnosis.backgroundDepthMedian > diagnosis.subjectDepthMedian
        val hasSignificantSubject = hasValidSubjectMask && mask!!.coverageRatio >= 0.10f ||
            diagnosis.faces.any { it.boundsNormalized.width * it.boundsNormalized.height >= config.faceMinRelativeArea }
        if (allowExperimentalBokeh && hasSubjectDepth && hasSignificantSubject) {
            val depthGap = diagnosis.backgroundDepthMedian - diagnosis.subjectDepthMedian
            val blurRadius = (depthGap * 0.6f).coerceIn(0.10f, 0.60f)
            operations += PlannedOperation(
                type = OperationType.OPTICAL_DEPTH_BOKEH,
                strength = blurRadius,
                rationale = "Desfoque optico progressivo guiado pelo DepthMap e SubjectMask, proporcional à distância do fundo, sem exagero artificial.",
            )
        } else {
            val reason = if (!allowExperimentalBokeh) {
                "Desfoque optico mantido fora da rota automatica ate validacao da mascara de sujeito."
            } else if (!diagnosis.hasDepthMap()) {
                "Mapa de profundidade nao disponível; desfoque optico dispensado."
            } else if (diagnosis.depthSeparationScore < config.depthSeparationThreshold) {
                "Separacao de profundidade insuficiente para desfoque optico progressivo."
            } else {
                "Nenhum sujeito destacado em primeiro plano; desfoque optico dispensado."
            }
            skipped += SkippedOperation(OperationType.OPTICAL_DEPTH_BOKEH, reason)
        }

        // 9. HIGHLIGHT_AND_SKIN_GUARD (proteção final de altas-luzes e tom de pele)
        val needsSkinGuard = diagnosis.highlightClipRatio >= config.sCurveMinHighlightClip ||
            diagnosis.faces.any { abs(it.skinChromaA) > config.wbTriggerLabA || abs(it.skinChromaB) > config.wbTriggerLabB }
        if (needsSkinGuard) {
            val strength = max(
                (diagnosis.highlightClipRatio - 0.01f) / 0.08f,
                diagnosis.faces.map { max(abs(it.skinChromaA), abs(it.skinChromaB)) }.maxOrNull() ?: 0f / 20f,
            ).coerceIn(0.20f, 0.70f)
            operations += PlannedOperation(
                type = OperationType.HIGHLIGHT_AND_SKIN_GUARD,
                strength = strength,
                rationale = "Protecao final de altas-luzes e tom de pele para evitar clipping e desvios cromaticos na pele.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.HIGHLIGHT_AND_SKIN_GUARD,
                "Altas-luzes e tom de pele ja estao protegidos dentro da tolerancia.",
            )
        }

        return EnhancementPlan(
            sceneProfile = diagnosis.sceneProfile,
            summaryLabel = buildSummaryLabel(diagnosis.sceneProfile, operations),
            isAlreadyBalanced = false,
            operations = operations,
            skipped = completeAuditTrail(operations, skipped, "Operacao dispensada fora da rota noturna."),
        )
    }

    private fun createNightScenePlan(
        diagnosis: ImageDiagnosis,
        operations: MutableList<PlannedOperation>,
        skipped: MutableList<SkippedOperation>,
    ): EnhancementPlan {
        val hviAvailable = runCatching { nightRestorationAvailable() }.getOrDefault(false)
        if (hviAvailable || diagnosis.adaptivePhotoRecipe != null) {
            operations += PlannedOperation(
                type = OperationType.NIGHT_RESTORATION,
                strength = diagnosis.nightConfidence.coerceIn(0.25f, 0.65f),
                rationale = when {
                    hviAvailable && diagnosis.adaptivePhotoRecipe != null ->
                        "Aplica HVI-CIDNet local com intensidade limitada pela confianca noturna; receita AdaptivePhotoNet permanece como fallback."
                    hviAvailable ->
                        "Aplica HVI-CIDNet local com intensidade limitada pela confianca noturna, sem depender de receita AdaptivePhotoNet."
                    else ->
                        "Aplica a receita local disponivel com intensidade limitada pela confianca noturna."
                },
            )
        }
        if (diagnosis.highlightClipRatio >= config.sCurveMinHighlightClip || diagnosis.faces.isNotEmpty()) {
            operations += PlannedOperation(
                type = OperationType.HIGHLIGHT_AND_SKIN_GUARD,
                strength = config.lowKeyNightFaceStrength,
                rationale = "Protege pontos de luz e tons de pele durante o ajuste noturno.",
            )
        }

        val usedTypes = operations.mapTo(mutableSetOf()) { it.type }
        skipped += OperationType.entries
            .filterNot { it in usedTypes }
            .map { type ->
                val reason = when (type) {
                    OperationType.RAW_HDR_MERGE -> RAW_BURST_UNAVAILABLE_REASON
                    OperationType.NEURAL_AWB -> "Modelo FC4 validado ainda indisponivel; balanço neural dispensado."
                    OperationType.RESIDUAL_DENOISE -> if (diagnosis.residualNoiseLevel >= config.nightResidualNoiseThreshold) {
                        "Modelo NAFNet validado ainda indisponivel; denoise neural dispensado apesar do ruido medido."
                    } else {
                        "Ruido residual abaixo do limiar e modelo NAFNet nao disponivel."
                    }
                    OperationType.NIGHT_RESTORATION -> if (!hviAvailable && diagnosis.adaptivePhotoRecipe == null) {
                        "HVI-CIDNet e receita AdaptivePhotoNet indisponiveis; restauracao neural noturna dispensada."
                    } else {
                        "Sem capacidade local compativel; restauracao neural noturna dispensada."
                    }
                    OperationType.HIGHLIGHT_AND_SKIN_GUARD -> "Sem clipping ou rosto detectado para protecao adicional."
                    else -> "Dispensada na rota noturna para evitar amplificacao de ruido ou alteracao global da cena."
                }
                SkippedOperation(type, reason)
            }

        return EnhancementPlan(
            sceneProfile = diagnosis.sceneProfile,
            summaryLabel = "Cena noturna: ${operations.size} etapas condicionais",
            isAlreadyBalanced = false,
            operations = operations,
            skipped = skipped,
        )
    }

    private fun createLowKeyNightPlan(
        diagnosis: ImageDiagnosis,
        operations: MutableList<PlannedOperation>,
        skipped: MutableList<SkippedOperation>,
    ): EnhancementPlan {
        // Preserve deep blacks in background while allowing controlled recovery on subject.
        // 1. EXPOSURE_AND_CCM_RECOVERY (controlled, reduced intensity on subject)
        val minFace = diagnosis.minFaceLuminance
        val exposureStrength = config.lowKeyNightTextureStrength
        operations += PlannedOperation(
            type = OperationType.EXPOSURE_AND_CCM_RECOVERY,
            strength = exposureStrength,
            rationale = "Recuperação controlada de exposição e matriz de cor no sujeito, preservando pretos profundos do fundo em cena noturna.",
        )

        // 2. ADAPTIVE_PHOTO_RETOUCH (controlled)
        operations += PlannedOperation(
            type = OperationType.ADAPTIVE_PHOTO_RETOUCH,
            strength = config.lowKeyNightTextureStrength,
            rationale = "Revelação parametrica suave em cena noturna low-key, mantendo a atmosfera original.",
        )

        // 3. MASKED_3D_LUT_GRADING (controlled)
        if (abs(diagnosis.labMeanA) >= config.wbTriggerLabA || abs(diagnosis.labMeanB) >= config.wbTriggerLabB) {
            operations += PlannedOperation(
                type = OperationType.MASKED_3D_LUT_GRADING,
                strength = config.lowKeyNightFaceStrength,
                rationale = "Gradacao 3D LUT suave por mascara, suavizando dominante extrema sem lavar a atmosfera noturna.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.MASKED_3D_LUT_GRADING,
                "Temperatura de cor noturna preservada; gradacao por mascara dispensada.",
            )
        }

        // 4. PORTRAIT_RELIGHT_AND_FILL (controlled on subject only)
        if (minFace != null && minFace < 0.40f) {
            val gentleFaceStrength = ((0.42f - minFace) / 0.30f).coerceIn(0.15f, 0.38f)
            operations += PlannedOperation(
                type = OperationType.PORTRAIT_RELIGHT_AND_FILL,
                strength = gentleFaceStrength,
                rationale = "Equilíbrio facial sutil em cena noturna preservando o fundo escuro.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.PORTRAIT_RELIGHT_AND_FILL,
                "Assunto em cena noturna ja possui iluminacao adequada.",
            )
        }

        // 5. GENERATIVE_TEXTURE_SYNTHESIS (controlled, reduced intensity)
        val nightTextureStrength = config.lowKeyNightTextureStrength.coerceIn(0.15f, 0.45f)
        if (diagnosis.noiseEstimate >= config.highNoiseThreshold * 0.8f ||
            diagnosis.sharpnessScore < config.textureSharpnessThreshold) {
            operations += PlannedOperation(
                type = OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
                strength = nightTextureStrength,
                rationale = "Síntese de textura controlada no sujeito em cena noturna, com intensidade reduzida para preservar pretos profundos.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.GENERATIVE_TEXTURE_SYNTHESIS,
                "Textura noturna dentro do aceitável; síntese dispensada para preservar a atmosfera low-key.",
            )
        }

        // 6. FACE_DETAIL_RESTORATION (controlled)
        val eligibleFace = diagnosis.faces.firstOrNull { face ->
            val area = face.boundsNormalized.width * face.boundsNormalized.height
            area >= config.faceMinRelativeArea &&
                (diagnosis.faceSharpnessScore < config.faceMinSharpnessThreshold ||
                    diagnosis.faceNoiseEstimate > config.faceMaxNoiseThreshold)
        }
        if (eligibleFace != null) {
            operations += PlannedOperation(
                type = OperationType.FACE_DETAIL_RESTORATION,
                strength = config.lowKeyNightFaceStrength,
                rationale = "Restauracao facial suave em cena noturna, apenas nos recortes que precisarem, preservando pretos profundos.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.FACE_DETAIL_RESTORATION,
                if (diagnosis.faces.isEmpty()) {
                    "Nenhum rosto detectado para restauração facial em cena noturna."
                } else {
                    "Rosto ja nítido e limpo: restauração facial dispensada em cena noturna."
                },
            )
        }

        // 7. FREQUENCY_SEPARATION_FUSION (skipped in low-key night)
        skipped += SkippedOperation(
            OperationType.FREQUENCY_SEPARATION_FUSION,
            "Fusao de frequencias dispensada em cena noturna intencional para evitar ruido nas sombras.",
        )

        // 8. OPTICAL_DEPTH_BOKEH (skipped in low-key night)
        skipped += SkippedOperation(
            OperationType.OPTICAL_DEPTH_BOKEH,
            "Desfoque optico dispensado em cena noturna low-key para preservar a atmosfera original.",
        )

        if (!diagnosis.hasRawBurst) {
            skipped += SkippedOperation(
                OperationType.RAW_HDR_MERGE,
                RAW_BURST_UNAVAILABLE_REASON,
            )
        }
        skipped += SkippedOperation(
            OperationType.RESIDUAL_DENOISE,
            if (diagnosis.residualNoiseLevel >= config.nightResidualNoiseThreshold) {
                "Modelo NAFNet validado ainda indisponivel; denoise dispensado para manter a rota low-key previsivel."
            } else {
                "Ruido residual dentro da tolerancia para a cena low-key."
            },
        )
        skipped += SkippedOperation(
            OperationType.NEURAL_AWB,
            "Balanço de branco neural dispensado para preservar a dominante intencional da cena.",
        )
        skipped += SkippedOperation(
            OperationType.NIGHT_RESTORATION,
            "Restauracao global dispensada para preservar sombras e contraste low-key intencionais.",
        )

        // 9. HIGHLIGHT_AND_SKIN_GUARD (controlled)
        if (diagnosis.highlightClipRatio >= config.sCurveMinHighlightClip) {
            operations += PlannedOperation(
                type = OperationType.HIGHLIGHT_AND_SKIN_GUARD,
                strength = config.lowKeyNightFaceStrength,
                rationale = "Protecao discreta de altas-luzes e tom de pele em cena noturna.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.HIGHLIGHT_AND_SKIN_GUARD,
                "Altas-luzes noturnas dentro da tolerancia; protecao final dispensada.",
            )
        }

        val summary = if (operations.isEmpty()) {
            "Cena noturna intencional preservada sem alterar sombras"
        } else {
            val unit = if (operations.size == 1) "etapa" else "etapas"
            "Cena noturna preservada com ajuste pontual (${operations.size} $unit)"
        }
        return EnhancementPlan(
            sceneProfile = SceneProfile.LOW_KEY_NIGHT,
            summaryLabel = summary,
            isAlreadyBalanced = false,
            operations = operations,
            skipped = completeAuditTrail(operations, skipped, "Operacao nao necessaria na cena low-key."),
        )
    }

    private fun isAlreadyBalanced(diagnosis: ImageDiagnosis): Boolean {
        if (diagnosis.isIntentionalLowKeyNight) return false
        val inLumaRange = diagnosis.meanLuminance in
            config.balancedMinMeanLuminance..config.balancedMaxMeanLuminance
        val goodContrast = diagnosis.contrastSpan >= config.balancedMinContrastSpan
        val richMidtones = diagnosis.midtoneStdDev >= config.balancedMinMidtoneStdDev
        val lowShadowClip = diagnosis.shadowClipRatio <= config.balancedMaxShadowClipRatio
        val lowHighlightClip = diagnosis.highlightClipRatio <= config.balancedMaxHighlightClipRatio
        val goodSaturation = diagnosis.saturationMean in
            config.balancedMinSaturationMean..config.balancedMaxSaturationMean
        val neutralWb = abs(diagnosis.labMeanA) < config.balancedMaxLabA &&
            abs(diagnosis.labMeanB) < config.balancedMaxLabB
        val crispOptics = diagnosis.sharpnessScore >= config.balancedMinSharpness
        val facesWellLit = diagnosis.faces.all { it.faceLuminance >= config.balancedMinFaceLuminance }
        val minFace = diagnosis.minFaceLuminance
        val faceNotBacklit = minFace == null ||
            (diagnosis.backgroundLuminance - minFace) <= config.balancedMaxBacklitGap
        val mask = diagnosis.subjectMask
        val maskNotBacklit = mask == null ||
            mask.coverageRatio !in 0.04f..0.75f ||
            (mask.backgroundLuminance - mask.subjectLuminance) <= config.balancedMaxBacklitGap
        return inLumaRange &&
            goodContrast &&
            richMidtones &&
            lowShadowClip &&
            lowHighlightClip &&
            goodSaturation &&
            neutralWb &&
            crispOptics &&
            facesWellLit &&
            faceNotBacklit &&
            maskNotBacklit
    }

    private fun computeBaseRetouchStrength(diagnosis: ImageDiagnosis): Float {
        val underexposed = diagnosis.meanLuminance < config.underexposedMinMeanLuminance
        val overexposed = diagnosis.meanLuminance > config.overexposedMinMeanLuminance
        val lowContrast = diagnosis.contrastSpan < config.claheMaxContrastSpan
        val needs = listOf(underexposed, overexposed, lowContrast).count { it }
        return when {
            needs >= 2 -> 0.80f
            needs == 1 -> 0.55f
            else -> 0.35f
        }
    }

    private fun addRawBurstOperationIfAvailable(
        diagnosis: ImageDiagnosis,
        operations: MutableList<PlannedOperation>,
    ) {
        if (diagnosis.hasRawBurst && operations.none { it.type == OperationType.RAW_HDR_MERGE }) {
            operations += PlannedOperation(
                type = OperationType.RAW_HDR_MERGE,
                strength = 1f,
                rationale = "Burst RAW validado para o mesmo JPEG, geometria, orientacao e movimento compativeis.",
            )
        }
    }

    private fun allSkipped(reason: String): List<SkippedOperation> =
        OperationType.entries.map { type ->
            SkippedOperation(
                type,
                if (type == OperationType.RAW_HDR_MERGE) RAW_BURST_UNAVAILABLE_REASON else reason,
            )
        }

    private fun completeAuditTrail(
        operations: List<PlannedOperation>,
        skipped: List<SkippedOperation>,
        reason: String,
    ): List<SkippedOperation> {
        val accounted = operations.mapTo(mutableSetOf()) { it.type }
            .apply { addAll(skipped.map { it.type }) }
        return skipped + OperationType.entries
            .filterNot { it in accounted }
            .map { type ->
                SkippedOperation(
                    type,
                    if (type == OperationType.RAW_HDR_MERGE) RAW_BURST_UNAVAILABLE_REASON else reason,
                )
            }
    }

    private fun buildSummaryLabel(profile: SceneProfile, operations: List<PlannedOperation>): String {
        val count = operations.size
        val suffix = if (count == 1) "1 ajuste" else "$count ajustes"
        return "${profile.displayLabel}: $suffix aplicados"
    }

    private fun formatPercent(ratio: Float): String {
        val pct = (ratio.coerceIn(0f, 1f) * 100f).toInt()
        return "$pct%"
    }

    private fun clamp(value: Float, min: Float, max: Float): Float = value.coerceIn(min, max)

    private fun Float.absoluteValue(): Float = abs(this)

    private companion object {
        const val RAW_BURST_UNAVAILABLE_REASON =
            "Burst RAW experimental sem conexao CameraX com o roteador; mantido o quadro de entrada."
    }
}
