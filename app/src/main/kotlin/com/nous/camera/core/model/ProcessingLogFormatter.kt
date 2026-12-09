package com.nous.camera.core.model

import java.util.Locale

/** Formats a shareable technical trace without embedding image pixels, URIs, or filenames. */
object ProcessingLogFormatter {
    const val FORMAT_VERSION = 1

    fun format(
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        quality: QualityReport,
        routerAccelerator: String,
        routerDurationMs: Long,
        executedModels: List<String> = emptyList(),
    ): String = buildString {
        appendLine("NOUS-Camera processing log")
        appendLine("format_version=$FORMAT_VERSION")
        appendLine("image=${diagnosis.width}x${diagnosis.height}")
        appendLine("scene=${diagnosis.sceneProfile}")
        appendLine("portrait=${diagnosis.hasPortrait}; faces=${diagnosis.faces.size}; night=${diagnosis.isNightScene}")
        appendLine("face_detector.status=${diagnosis.faceDetectionStatus.name.lowercase(Locale.ROOT)}")
        appendLine("analysis_ms=${diagnosis.analysisDurationMs}")
        appendLine("analysis.mean_luminance=${diagnosis.meanLuminance.fmt()}")
        appendLine("analysis.shadow_clip=${diagnosis.shadowClipRatio.fmt()}")
        appendLine("analysis.highlight_clip=${diagnosis.highlightClipRatio.fmt()}")
        appendLine("analysis.contrast_span=${diagnosis.contrastSpan.fmt()}")
        appendLine("analysis.noise=${diagnosis.noiseEstimate.fmt()}")
        appendLine("model.adaptive_photo_net.status=${diagnosis.adaptivePhotoNetStatus}")
        appendLine("model.adaptive_photo_net.duration_ms=${diagnosis.adaptivePhotoNetDurationMs}")
        diagnosis.adaptivePhotoNetFailure?.let { appendLine("model.adaptive_photo_net.failure=recorded") }
        diagnosis.adaptivePhotoRecipe?.let { recipe ->
            appendLine("model.adaptive_photo_net.style_id=${recipe.styleId}")
            appendLine("model.adaptive_photo_net.parameters=${recipe.parameters.joinToString(",") { it.fmt() }}")
            appendLine("model.adaptive_photo_net.scene_probabilities=${recipe.sceneProbabilities.joinToString(",") { it.fmt() }}")
        }
        appendLine("decision.scene=${plan.sceneProfile}; balanced=${plan.isAlreadyBalanced}; summary=${plan.summaryLabel}")
        plan.operations.forEach {
            appendLine("operation.${it.type.name}.outcome=${quality.operationOutcomes[it.type] ?: "not_reported"}")
            appendLine("operation.planned=${it.type.name}; strength=${it.strength.fmt()}; reason=${it.rationale}")
            val modelLabel = MODEL_LABELS[it.type]
            if (modelLabel != null) {
                val outcome = when {
                    executedModels.any { model -> model.contains(modelLabel, ignoreCase = true) } -> "executed"
                    it.type == OperationType.ADAPTIVE_PHOTO_RETOUCH && diagnosis.adaptivePhotoRecipe == null ->
                        "fallback:${diagnosis.adaptivePhotoNetStatus}"
                    else -> "no_result_fallback_or_not_reported"
                }
                appendLine("model.$modelLabel.outcome=$outcome")
            }
        }
        plan.skipped.forEach {
            appendLine("operation.skipped=${it.type.name}; reason=${it.reason}")
        }
        appendLine("router.accelerator=$routerAccelerator")
        appendLine("router.duration_ms=$routerDurationMs")
        appendLine("router.models_executed=${executedModels.joinToString(",").ifBlank { "none" }}")
        quality.outputMeanRgbDelta?.let { appendLine("output.mean_abs_rgb_delta=${it.fmt()}") }
        appendLine("quality.passed=${quality.passed}")
        appendLine("quality.ssim=${quality.structuralSimilarity.fmt()}")
        appendLine("quality.highlight_clip_delta=${quality.highlightClipDelta.fmt()}")
        appendLine("quality.skin_hue_locked=${quality.skinHueLocked}")
        appendLine("quality.recommended_alpha=${quality.recommendedAlpha.fmt()}")
        quality.adjustmentNotes.forEach { appendLine("quality.note=$it") }
        appendLine("processing.total_ms=${quality.totalProcessingMs}")
        appendLine("processing.active_accelerator=${quality.activeAccelerator}")
        appendLine("privacy=image pixels and source URI are not included in this text log")
    }

    private fun Float.fmt(): String = String.format(Locale.US, "%.5f", this)

    private val MODEL_LABELS = mapOf(
        OperationType.EXPOSURE_AND_CCM_RECOVERY to "Zero-DCE",
        OperationType.ADAPTIVE_PHOTO_RETOUCH to "AdaptivePhotoNet",
        OperationType.MASKED_3D_LUT_GRADING to "Adaptive 3D LUT",
        OperationType.GENERATIVE_TEXTURE_SYNTHESIS to "Texture Synthesis",
        OperationType.FACE_DETAIL_RESTORATION to "CodeFormer",
        OperationType.NIGHT_RESTORATION to "HVI-CIDNet",
    )
}
