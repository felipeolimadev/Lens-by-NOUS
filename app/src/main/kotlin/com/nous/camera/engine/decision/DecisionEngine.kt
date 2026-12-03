package com.nous.camera.engine.decision

import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SkippedOperation
import kotlin.math.abs
import kotlin.math.max

/**
 * Calibratable thresholds for the deterministic [DecisionEngine].
 */
data class DecisionCalibrationConfig(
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
    val underexposedMinMeanLuminance: Float = 0.42f,
    val underexposedMaxShadowClipRatio: Float = 0.12f,
    val overexposedMinHighlightClipRatio: Float = 0.03f,
    val overexposedMinMeanLuminance: Float = 0.72f,
    val backlitProtectedBackgroundMinLuminance: Float = 0.44f,
    val underlitFaceThreshold: Float = 0.45f,
    val backlitFaceMaxLuminance: Float = 0.52f,
    val backlitDeltaThreshold: Float = 0.16f,
    val underlitSubjectMaskThreshold: Float = 0.42f,
    val wbTriggerLabA: Float = 5.5f,
    val wbTriggerLabB: Float = 7.0f,
    val claheMaxContrastSpan: Float = 0.48f,
    val claheMaxMidtoneStdDev: Float = 0.16f,
    val claheMidContrastSpan: Float = 0.56f,
    val claheLowLumaThreshold: Float = 0.46f,
    val sCurveMaxContrastSpan: Float = 0.72f,
    val sCurveMaxMidtoneStdDev: Float = 0.20f,
    val sCurveMinHighlightClip: Float = 0.02f,
    val sCurveMinShadowClip: Float = 0.04f,
    val vibranceMaxSaturationMean: Float = 0.36f,
    val highNoiseThreshold: Float = 0.020f,
    val moderateNoiseThreshold: Float = 0.011f,
    val microSharpenMaxSharpness: Float = 0.018f,
    val microSharpenNoiseLimit: Float = 0.020f,
)

/**
 * Pure Kotlin deterministic rule engine that selects only warranted computational
 * photography steps and emits a full audit trail of applied and skipped operations.
 */
class DecisionEngine(
    private val config: DecisionCalibrationConfig = DecisionCalibrationConfig(),
) {

    fun createPlan(diagnosis: ImageDiagnosis): EnhancementPlan {
        val adaptiveRecipe = diagnosis.adaptivePhotoRecipe
        if (adaptiveRecipe != null && !diagnosis.isIntentionalLowKeyNight) {
            val applied = PlannedOperation(
                type = OperationType.ADAPTIVE_PHOTO_RETOUCH,
                strength = 1f,
                rationale = "AdaptivePhotoNet analisou a miniatura e propôs uma receita aplicada à imagem original em resolução nativa.",
            )
            return EnhancementPlan(
                sceneProfile = diagnosis.sceneProfile,
                summaryLabel = "Revelação adaptativa: receita ${if (adaptiveRecipe.styleId == 3) "Retrato" else "Natural"}",
                isAlreadyBalanced = false,
                operations = listOf(applied),
                skipped = OperationType.entries
                    .filter { it != OperationType.ADAPTIVE_PHOTO_RETOUCH }
                    .map { op ->
                        SkippedOperation(
                            type = op,
                            reason = "A receita adaptativa reúne os ajustes globais de exposição, tom e cor em uma única etapa.",
                        )
                    },
            )
        }

        if (isAlreadyBalanced(diagnosis)) {
            val skippedAll = OperationType.entries.map { op ->
                SkippedOperation(
                    type = op,
                    reason = "Fotografia já equilibrada em exposição, contraste e cor.",
                )
            }
            return EnhancementPlan(
                sceneProfile = diagnosis.sceneProfile,
                summaryLabel = "Luz e cor equilibradas: fotografia preservada intacta",
                isAlreadyBalanced = true,
                operations = emptyList(),
                skipped = skippedAll,
            )
        }

        if (diagnosis.isIntentionalLowKeyNight) {
            return createLowKeyNightPlan(diagnosis)
        }

        val operations = mutableListOf<PlannedOperation>()
        val skipped = mutableListOf<SkippedOperation>()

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

        // 1. EXPOSURE_CURVE_RECOVERY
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
            val rationale = if (underexposed) {
                "Recupera sombras e exposição média (${formatPercent(diagnosis.meanLuminance)}) com mapa de curvas em resolução nativa."
            } else {
                "Suaviza altas-luzes intensas (${formatPercent(diagnosis.highlightClipRatio)} em corte) mantendo detalhe tonal."
            }
            operations += PlannedOperation(
                type = OperationType.EXPOSURE_CURVE_RECOVERY,
                strength = strength,
                rationale = rationale,
            )
        } else {
            val reason = if (hasBrightBacklitBackground) {
                "Fundo já bem exposto em contraluz; recuperação global evitada para não estourar o fundo."
            } else {
                "Exposição global dentro da faixa saudável."
            }
            skipped += SkippedOperation(OperationType.EXPOSURE_CURVE_RECOVERY, reason)
        }

        // 2. PORTRAIT_SELECTIVE_FILL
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
            val rationale = when {
                needsFaceFill && isBacklitPortrait && minFace != null ->
                    "Ilumina seletivamente o rosto em contraluz (${formatPercent(minFace)} vs fundo ${formatPercent(diagnosis.backgroundLuminance)}) preservando o tom de pele."
                needsFaceFill && minFace != null ->
                    "Eleva suavemente a luminância facial (${formatPercent(minFace)}) mantendo a textura natural da pele."
                mask != null && maskBacklitGap > config.backlitDeltaThreshold ->
                    "Ilumina seletivamente o sujeito segmentado em contraluz (${formatPercent(mask.subjectLuminance)} vs fundo ${formatPercent(mask.backgroundLuminance)}) sem halos."
                else ->
                    "Recupera suavemente a luminância do sujeito principal (${formatPercent(mask!!.subjectLuminance)}) mantendo o fundo equilibrado."
            }
            operations += PlannedOperation(
                type = OperationType.PORTRAIT_SELECTIVE_FILL,
                strength = strength,
                rationale = rationale,
            )
        } else {
            val reason = when {
                diagnosis.faces.isEmpty() && !hasValidSubjectMask ->
                    "Nenhum rosto ou sujeito destacado detectado na cena."
                diagnosis.faces.isNotEmpty() ->
                    "Rostos detectados já apresentam luminância adequada."
                else ->
                    "Sujeito segmentado já apresenta exposição adequada frente ao fundo."
            }
            skipped += SkippedOperation(OperationType.PORTRAIT_SELECTIVE_FILL, reason)
        }

        // 3. WHITE_BALANCE_NEUTRALIZATION
        val absA = abs(diagnosis.labMeanA)
        val absB = abs(diagnosis.labMeanB)
        if (absA >= config.wbTriggerLabA || absB >= config.wbTriggerLabB) {
            val strength = max(absA / 18f, absB / 24f).coerceIn(0.20f, 0.85f)
            val castHint = when {
                diagnosis.labMeanB >= config.wbTriggerLabB -> "amarelado quente"
                diagnosis.labMeanB <= -config.wbTriggerLabB -> "azulado frio"
                diagnosis.labMeanA <= -config.wbTriggerLabA -> "esverdeado"
                else -> "magenta"
            }
            operations += PlannedOperation(
                type = OperationType.WHITE_BALANCE_NEUTRALIZATION,
                strength = strength,
                rationale = "Neutraliza desvio $castHint no espaço CIE LAB com proteção para tons de pele.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.WHITE_BALANCE_NEUTRALIZATION,
                "Balanço de branco neutro dentro da tolerância natural.",
            )
        }

        // 4. LOCAL_CONTRAST_LAB_CLAHE
        val needsLocalContrast = diagnosis.contrastSpan < config.claheMaxContrastSpan ||
            diagnosis.midtoneStdDev < config.claheMaxMidtoneStdDev ||
            (diagnosis.contrastSpan < config.claheMidContrastSpan &&
                diagnosis.meanLuminance < config.claheLowLumaThreshold)
        if (needsLocalContrast) {
            val spanDeficit = ((config.claheMidContrastSpan - diagnosis.contrastSpan) / 0.34f).coerceAtLeast(0f)
            val midtoneDeficit = ((0.20f - diagnosis.midtoneStdDev) / 0.12f).coerceAtLeast(0f)
            val strength = max(spanDeficit, midtoneDeficit).coerceIn(0.22f, 0.80f)
            operations += PlannedOperation(
                type = OperationType.LOCAL_CONTRAST_LAB_CLAHE,
                strength = strength,
                rationale = "Amplia contraste local apenas no canal L* (CIE LAB) sem saturar cores.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.LOCAL_CONTRAST_LAB_CLAHE,
                "Contraste local já apresenta boa amplitude dinâmica (span ${formatPercent(diagnosis.contrastSpan)}).",
            )
        }

        // 5. TONAL_S_CURVE_AND_PRESENCE
        val needsTonalSCurve = diagnosis.contrastSpan < config.sCurveMaxContrastSpan ||
            diagnosis.midtoneStdDev < config.sCurveMaxMidtoneStdDev ||
            diagnosis.highlightClipRatio >= config.sCurveMinHighlightClip ||
            diagnosis.shadowClipRatio >= config.sCurveMinShadowClip
        if (needsTonalSCurve) {
            val spanNeed = ((config.sCurveMaxContrastSpan - diagnosis.contrastSpan) / 0.40f).coerceAtLeast(0f)
            val midtoneNeed = ((config.sCurveMaxMidtoneStdDev - diagnosis.midtoneStdDev) / 0.12f).coerceAtLeast(0f)
            val clipNeed = max(
                (diagnosis.highlightClipRatio - 0.01f) / 0.08f,
                (diagnosis.shadowClipRatio - 0.02f) / 0.18f,
            ).coerceAtLeast(0f)
            val strength = max(spanNeed, max(midtoneNeed, clipNeed)).coerceIn(0.28f, 0.78f)
            operations += PlannedOperation(
                type = OperationType.TONAL_S_CURVE_AND_PRESENCE,
                strength = strength,
                rationale = "Aplica curva tonal S suave e micro-contraste de presença preservando altas luzes e sombras.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.TONAL_S_CURVE_AND_PRESENCE,
                "Curva dinâmica e proteção de extremos já estão equilibradas.",
            )
        }

        // 6. SELECTIVE_COLOR_VIBRANCE
        val needsVibrance = diagnosis.saturationMean < config.vibranceMaxSaturationMean &&
            !diagnosis.isIntentionalLowKeyNight
        if (needsVibrance) {
            val strength = ((0.38f - diagnosis.saturationMean) / 0.26f).coerceIn(0.24f, 0.75f)
            operations += PlannedOperation(
                type = OperationType.SELECTIVE_COLOR_VIBRANCE,
                strength = strength,
                rationale = "Realça vibrância seletiva em tons opacos protegendo pele e cores já saturadas.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.SELECTIVE_COLOR_VIBRANCE,
                "Saturação média (${formatPercent(diagnosis.saturationMean)}) já apresenta riqueza cromática adequada.",
            )
        }

        // 7. SHADOW_CHROMA_DENOISE
        val liftingExposure = operations.any {
            it.type == OperationType.EXPOSURE_CURVE_RECOVERY ||
                it.type == OperationType.PORTRAIT_SELECTIVE_FILL
        }
        val needsChromaDenoise = diagnosis.noiseEstimate >= config.highNoiseThreshold ||
            (liftingExposure &&
                (diagnosis.noiseEstimate >= config.moderateNoiseThreshold ||
                    diagnosis.meanLuminance < 0.30f ||
                    diagnosis.shadowClipRatio > 0.18f))
        if (needsChromaDenoise) {
            val noiseFactor = (diagnosis.noiseEstimate / 0.05f).coerceIn(0.22f, 0.85f)
            val lowLightFloor = if (liftingExposure && diagnosis.meanLuminance < 0.30f) 0.32f else 0.20f
            val strength = max(noiseFactor, lowLightFloor).coerceIn(0.20f, 0.85f)
            operations += PlannedOperation(
                type = OperationType.SHADOW_CHROMA_DENOISE,
                strength = strength,
                rationale = "Suaviza ruído cromático em áreas escuras após ganho de exposição.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.SHADOW_CHROMA_DENOISE,
                "Ruído cromático nas sombras está abaixo do limiar de intervenção.",
            )
        }

        // 8. OPTICAL_MICRO_SHARPEN
        val canSharpenSafely = diagnosis.sharpnessScore < config.microSharpenMaxSharpness &&
            diagnosis.noiseEstimate < config.microSharpenNoiseLimit
        if (canSharpenSafely) {
            val softness = ((config.microSharpenMaxSharpness - diagnosis.sharpnessScore) /
                config.microSharpenMaxSharpness).coerceIn(0.15f, 0.60f)
            operations += PlannedOperation(
                type = OperationType.OPTICAL_MICRO_SHARPEN,
                strength = softness,
                rationale = "Realça micro-nitidez óptica de bordas finas sem amplificar ruído.",
            )
        } else {
            val reason = if (diagnosis.noiseEstimate >= config.microSharpenNoiseLimit) {
                "Micro-nitidez dispensada para não amplificar granulação presente na imagem."
            } else {
                "Nitidez óptica original já está bem definida."
            }
            skipped += SkippedOperation(OperationType.OPTICAL_MICRO_SHARPEN, reason)
        }

        // 9. ADAPTIVE_PHOTO_RETOUCH (nao aplicada no fluxo tradicional por etapa)
        skipped += SkippedOperation(
            OperationType.ADAPTIVE_PHOTO_RETOUCH,
            "Revelacao adaptativa nao aplicada: esta cena segue o pipeline de regras deterministico por etapa.",
        )

        return EnhancementPlan(
            sceneProfile = diagnosis.sceneProfile,
            summaryLabel = buildSummaryLabel(diagnosis.sceneProfile, operations),
            isAlreadyBalanced = false,
            operations = operations,
            skipped = skipped,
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

    private fun createLowKeyNightPlan(diagnosis: ImageDiagnosis): EnhancementPlan {
        val operations = mutableListOf<PlannedOperation>()
        val skipped = mutableListOf<SkippedOperation>()

        // 1. EXPOSURE_CURVE_RECOVERY
        skipped += SkippedOperation(
            OperationType.EXPOSURE_CURVE_RECOVERY,
            "Cena noturna low-key intencional: sombras profundas preservadas sem lavar a exposição.",
        )

        // 2. PORTRAIT_SELECTIVE_FILL
        val minFace = diagnosis.minFaceLuminance
        if (minFace != null && minFace < 0.40f) {
            val gentleFaceStrength = ((0.42f - minFace) / 0.30f).coerceIn(0.15f, 0.38f)
            operations += PlannedOperation(
                type = OperationType.PORTRAIT_SELECTIVE_FILL,
                strength = gentleFaceStrength,
                rationale = "Equilíbrio facial sutil em cena noturna preservando o fundo escuro.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.PORTRAIT_SELECTIVE_FILL,
                "Assunto em cena noturna já possui iluminação adequada.",
            )
        }

        // 3. WHITE_BALANCE_NEUTRALIZATION
        if (abs(diagnosis.labMeanA) >= 11f || abs(diagnosis.labMeanB) >= 15f) {
            val gentleWb = max(abs(diagnosis.labMeanA) / 26f, abs(diagnosis.labMeanB) / 30f)
                .coerceIn(0.15f, 0.42f)
            operations += PlannedOperation(
                type = OperationType.WHITE_BALANCE_NEUTRALIZATION,
                strength = gentleWb,
                rationale = "Suaviza dominante extrema mantendo a atmosfera noturna original.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.WHITE_BALANCE_NEUTRALIZATION,
                "Temperatura de cor noturna preservada.",
            )
        }

        // 4. LOCAL_CONTRAST_LAB_CLAHE
        skipped += SkippedOperation(
            OperationType.LOCAL_CONTRAST_LAB_CLAHE,
            "Contraste local dispensado em cena noturna intencional para evitar ruído nas sombras.",
        )

        // 5. TONAL_S_CURVE_AND_PRESENCE
        skipped += SkippedOperation(
            OperationType.TONAL_S_CURVE_AND_PRESENCE,
            "Curva tonal S dispensada em cena noturna low-key para preservar pretos profundos intencionais.",
        )

        // 6. SELECTIVE_COLOR_VIBRANCE
        skipped += SkippedOperation(
            OperationType.SELECTIVE_COLOR_VIBRANCE,
            "Vibrância seletiva dispensada para manter a sobriedade cromática da cena noturna.",
        )

        // 7. SHADOW_CHROMA_DENOISE
        if (diagnosis.noiseEstimate >= config.highNoiseThreshold * 1.2f) {
            operations += PlannedOperation(
                type = OperationType.SHADOW_CHROMA_DENOISE,
                strength = (diagnosis.noiseEstimate / 0.06f).coerceIn(0.20f, 0.48f),
                rationale = "Limpeza discreta de ruído cromático noturno mantendo contraste e pretos.",
            )
        } else {
            skipped += SkippedOperation(
                OperationType.SHADOW_CHROMA_DENOISE,
                "Sombras noturnas suficientemente limpas sem necessidade de denoise.",
            )
        }

        // 8. OPTICAL_MICRO_SHARPEN
        skipped += SkippedOperation(
            OperationType.OPTICAL_MICRO_SHARPEN,
            "Micro-nitidez dispensada em cena noturna low-key para preservar naturalidade.",
        )

        // 9. ADAPTIVE_PHOTO_RETOUCH (nao aplicada no fluxo noturno intencional)
        skipped += SkippedOperation(
            OperationType.ADAPTIVE_PHOTO_RETOUCH,
            "Revelacao adaptativa nao aplicada: cena noturna intencional preservada pelo pipeline de regras deterministico.",
        )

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
            skipped = skipped,
        )
    }

    private fun buildSummaryLabel(
        profile: SceneProfile,
        operations: List<PlannedOperation>,
    ): String {
        val count = operations.size
        val suffix = if (count == 1) "1 ajuste" else "$count ajustes"
        return "${profile.displayLabel}: $suffix aplicados"
    }

    private fun formatPercent(ratio: Float): String {
        val pct = (ratio.coerceIn(0f, 1f) * 100f).toInt()
        return "$pct%"
    }
}
