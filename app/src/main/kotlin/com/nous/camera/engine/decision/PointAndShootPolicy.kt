package com.nous.camera.engine.decision

import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.SkippedOperation

/**
 * Natural point-and-shoot policy. A good photograph can legitimately need no retouch.
 * Thresholds are initial engineering defaults, not device-calibrated measurements.
 */
object PointAndShootPolicy {
    fun shouldReduceExposure(diagnosis: ImageDiagnosis): Boolean =
        diagnosis.meanLuminance > 0.74f && diagnosis.p05Luminance > 0.30f ||
            diagnosis.meanLuminance > 0.66f && diagnosis.highlightClipRatio > 0.08f && diagnosis.p05Luminance > 0.20f

    fun refine(diagnosis: ImageDiagnosis, proposal: EnhancementPlan): EnhancementPlan {
        val operations = mutableListOf<PlannedOperation>()
        fun add(type: OperationType, strength: Float, reason: String) {
            operations += PlannedOperation(type, strength.coerceIn(0f, 1f), reason)
        }
        fun proposed(type: OperationType) = proposal.operations.firstOrNull { it.type == type }

        if (diagnosis.hasRawBurst) {
            add(OperationType.RAW_HDR_MERGE, 1f, "Fusao RAW aprovada antes da revelacao.")
        }
        val face = diagnosis.minFaceLuminance
        val mask = diagnosis.subjectMask?.takeIf { it.coverageRatio in 0.04f..0.75f }
        val faceBacklit = face != null && face < 0.40f && diagnosis.backgroundLuminance - face > 0.16f
        val subjectBacklit = mask != null && mask.subjectLuminance < 0.38f &&
            mask.backgroundLuminance - mask.subjectLuminance > 0.20f
        val backlit = faceBacklit || subjectBacklit
        // An adequately lit portrait against a deliberately dark backdrop is
        // not automatically underexposed just because its whole-frame mean is low.
        val litPortraitOnDarkBackground = face != null && face >= 0.44f &&
            diagnosis.backgroundLuminance < face - 0.14f && diagnosis.meanLuminance < 0.34f &&
            diagnosis.contrastSpan >= 0.55f
        val lowKey = diagnosis.isIntentionalLowKeyNight || litPortraitOnDarkBackground
        val noisy = diagnosis.noiseEstimate >= 0.020f
        val under = diagnosis.meanLuminance < 0.36f && (diagnosis.p95Luminance < 0.82f ||
            (diagnosis.p05Luminance > 0.018f && diagnosis.shadowClipRatio < 0.25f))
        val over = shouldReduceExposure(diagnosis)

        if (!lowKey && diagnosis.isNightScene && !backlit && diagnosis.meanLuminance < 0.38f) {
            add(OperationType.NIGHT_RESTORATION, diagnosis.nightConfidence.coerceIn(0.25f, 0.60f),
                "Cena escura: restauracao noturna ou curva local conservadora.")
        } else if (!lowKey && !backlit && (under || over)) {
            add(OperationType.EXPOSURE_AND_CCM_RECOVERY, proposed(OperationType.EXPOSURE_AND_CCM_RECOVERY)?.strength?.coerceAtMost(0.65f) ?: 0.40f,
                "Correcao tonal global condicionada a exposicao real; altas luzes protegidas.")
        }

        if (backlit || (face != null && face < 0.32f && !lowKey)) {
            val strength = proposed(OperationType.PORTRAIT_RELIGHT_AND_FILL)?.strength ?: 0.40f
            add(OperationType.PORTRAIT_RELIGHT_AND_FILL, strength.coerceAtMost(if (lowKey) 0.25f else 0.65f),
                "Preenchimento seletivo do assunto, sem clarear o fundo.")
        }

        val tonalAlreadySelected = operations.any {
            it.type == OperationType.EXPOSURE_AND_CCM_RECOVERY ||
                it.type == OperationType.NIGHT_RESTORATION || it.type == OperationType.PORTRAIT_RELIGHT_AND_FILL
        }
        if (!lowKey && !tonalAlreadySelected && !noisy &&
            diagnosis.contrastSpan < 0.44f && diagnosis.midtoneStdDev < 0.17f) {
            add(OperationType.ADAPTIVE_PHOTO_RETOUCH, 0.35f,
                "Contraste baixo: receita natural limitada ou curva tonal deterministica.")
        }

        if (noisy && !diagnosis.hasRawBurst && operations.none { it.type == OperationType.NIGHT_RESTORATION }) {
            add(OperationType.RESIDUAL_DENOISE, if (lowKey) 0.25f else 0.40f,
                "Reducao conservadora de ruido cromatico, sem sintetizar textura.")
        }
        val used = operations.mapTo(mutableSetOf()) { it.type }
        val disabled = setOf(OperationType.GENERATIVE_TEXTURE_SYNTHESIS, OperationType.FACE_DETAIL_RESTORATION,
            OperationType.OPTICAL_DEPTH_BOKEH, OperationType.FREQUENCY_SEPARATION_FUSION,
            OperationType.MASKED_3D_LUT_GRADING, OperationType.NEURAL_AWB)
        val skipped = OperationType.entries.filterNot { it in used }.map { type ->
            SkippedOperation(type, if (type in disabled) "Fora do modo automatico natural; requer contrato e validacao dedicados."
                else "Sem indicacao suficiente para esta correcao.")
        }
        return EnhancementPlan(diagnosis.sceneProfile,
            if (operations.isEmpty()) "Original preservado" else "${operations.size} etapas planejadas",
            operations.isEmpty(), operations.sortedBy { op -> when (op.type) {
                OperationType.RAW_HDR_MERGE -> 0
                OperationType.RESIDUAL_DENOISE -> 1
                else -> 2
            } }, skipped)
    }
}
