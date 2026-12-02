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
    val balancedMinMeanLuminance: Float = 0.38f,
    val balancedMaxMeanLuminance: Float = 0.72f,
    val balancedMinContrastSpan: Float = 0.36f,
    val balancedMaxHighlightClipRatio: Float = 0.04f,
    val balancedMaxLabA: Float = 7f,
    val balancedMaxLabB: Float = 9f,
    val underlitFaceThreshold: Float = 0.38f,
    val backlitDeltaThreshold: Float = 0.22f,
    val highNoiseThreshold: Float = 0.022f,
    val moderateNoiseThreshold: Float = 0.012f,
    val microSharpenMaxSharpness: Float = 0.012f,
    val microSharpenNoiseLimit: Float = 0.018f,
)

/**
 * Pure Kotlin deterministic rule engine that selects only warranted computational
 * photography steps and emits a full audit trail of applied and skipped operations.
 */
class DecisionEngine(
    private val config: DecisionCalibrationConfig = DecisionCalibrationConfig(),
) {

    fun createPlan(diagnosis: ImageDiagnosis): EnhancementPlan {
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
            minFace < config.underlitFaceThreshold

        // 1. EXPOSURE_CURVE_RECOVERY
        val underexposed = diagnosis.meanLuminance < config.balancedMinMeanLuminance ||
            diagnosis.shadowClipRatio > 0.14f
        val overexposed = diagnosis.highlightClipRatio >= config.balancedMaxHighlightClipRatio ||
            diagnosis.meanLuminance > 0.76f
        val needsGlobalExposure = (underexposed || overexposed) &&
            !(isBacklitPortrait && diagnosis.meanLuminance >= config.balancedMinMeanLuminance && !overexposed)

        if (needsGlobalExposure) {
            val strength = if (underexposed) {
                val deficit = (0.44f - diagnosis.meanLuminance).coerceAtLeast(0.06f)
                val shadowBoost = diagnosis.shadowClipRatio * 0.35f
                ((deficit / 0.32f) + shadowBoost).coerceIn(0.20f, 0.92f)
            } else {
                val excess = max(
                    (diagnosis.highlightClipRatio - 0.03f) / 0.14f,
                    (diagnosis.meanLuminance - 0.72f) / 0.24f,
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
            val reason = if (isBacklitPortrait) {
                "Fundo já bem exposto em contraluz; recuperação global evitada para não estourar o fundo."
            } else {
                "Exposição global dentro da faixa saudável."
            }
            skipped += SkippedOperation(OperationType.EXPOSURE_CURVE_RECOVERY, reason)
        }

        // 2. PORTRAIT_SELECTIVE_FILL
        val needsFaceFill = minFace != null && (
            minFace < 0.42f ||
                (backlitGap > 0.18f && minFace < 0.48f)
            )
        if (needsFaceFill) {
            val faceDeficit = ((0.46f - minFace) / 0.30f).coerceAtLeast(0f)
            val backlightWeight = ((backlitGap - 0.15f) / 0.35f).coerceAtLeast(0f)
            val strength = max(faceDeficit, backlightWeight * 0.9f).coerceIn(0.22f, 0.90f)
            val rationale = if (isBacklitPortrait) {
                "Ilumina seletivamente o rosto em contraluz (${formatPercent(minFace)} vs fundo ${formatPercent(diagnosis.backgroundLuminance)}) preservando o tom de pele."
            } else {
                "Eleva suavemente a luminância facial (${formatPercent(minFace)}) mantendo a textura natural da pele."
            }
            operations += PlannedOperation(
                type = OperationType.PORTRAIT_SELECTIVE_FILL,
                strength = strength,
                rationale = rationale,
            )
        } else {
            val reason = if (diagnosis.faces.isEmpty()) {
                "Nenhum rosto detectado na cena."
            } else {
                "Rostos detectados já apresentam luminância adequada."
            }
            skipped += SkippedOperation(OperationType.PORTRAIT_SELECTIVE_FILL, reason)
        }

        // 3. WHITE_BALANCE_NEUTRALIZATION
        val absA = abs(diagnosis.labMeanA)
        val absB = abs(diagnosis.labMeanB)
        if (absA >= config.balancedMaxLabA || absB >= config.balancedMaxLabB) {
            val strength = max(absA / 18f, absB / 24f).coerceIn(0.20f, 0.85f)
            val castHint = when {
                diagnosis.labMeanB >= config.balancedMaxLabB -> "amarelado quente"
                diagnosis.labMeanB <= -config.balancedMaxLabB -> "azulado frio"
                diagnosis.labMeanA <= -config.balancedMaxLabA -> "esverdeado"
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
        val needsLocalContrast = diagnosis.contrastSpan < config.balancedMinContrastSpan ||
            (diagnosis.contrastSpan < 0.46f && diagnosis.meanLuminance < 0.42f)
        if (needsLocalContrast) {
            val strength = ((0.44f - diagnosis.contrastSpan) / 0.28f).coerceIn(0.18f, 0.80f)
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

        // 5. SHADOW_CHROMA_DENOISE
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

        // 6. OPTICAL_MICRO_SHARPEN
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
        val lowHighlightClip = diagnosis.highlightClipRatio < config.balancedMaxHighlightClipRatio
        val lowShadowClip = diagnosis.shadowClipRatio <= 0.14f
        val neutralWb = abs(diagnosis.labMeanA) < config.balancedMaxLabA &&
            abs(diagnosis.labMeanB) < config.balancedMaxLabB
        val facesWellLit = diagnosis.faces.all { it.faceLuminance >= config.underlitFaceThreshold }
        val minFace = diagnosis.minFaceLuminance
        val notBacklit = minFace == null ||
            (diagnosis.backgroundLuminance - minFace) <= config.backlitDeltaThreshold ||
            minFace >= config.underlitFaceThreshold
        return inLumaRange &&
            goodContrast &&
            lowHighlightClip &&
            lowShadowClip &&
            neutralWb &&
            facesWellLit &&
            notBacklit
    }

    private fun createLowKeyNightPlan(diagnosis: ImageDiagnosis): EnhancementPlan {
        val operations = mutableListOf<PlannedOperation>()
        val skipped = mutableListOf<SkippedOperation>()

        skipped += SkippedOperation(
            OperationType.EXPOSURE_CURVE_RECOVERY,
            "Cena noturna low-key intencional: sombras profundas preservadas sem lavar a exposição.",
        )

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

        skipped += SkippedOperation(
            OperationType.LOCAL_CONTRAST_LAB_CLAHE,
            "Contraste local dispensado em cena noturna intencional para evitar ruído nas sombras.",
        )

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

        skipped += SkippedOperation(
            OperationType.OPTICAL_MICRO_SHARPEN,
            "Micro-nitidez dispensada em cena noturna low-key para preservar naturalidade.",
        )

        val summary = if (operations.isEmpty()) {
            "Cena noturna intencional preservada sem alterar sombras"
        } else {
            "Cena noturna preservada com ajuste pontual (${operations.size} etapa)"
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
