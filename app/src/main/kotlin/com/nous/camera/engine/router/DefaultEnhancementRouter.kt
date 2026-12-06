package com.nous.camera.engine.router

import android.graphics.Bitmap
import android.graphics.Color
import com.nous.camera.core.model.AdaptivePhotoRecipe
import com.nous.camera.core.model.DepthMap
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.SubjectMask
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.OperationExecution
import com.nous.camera.core.model.pipeline.OperationExecutionStatus
import com.nous.camera.core.model.pipeline.RouterOutput
import com.nous.camera.engine.analyzer.PurePixelMetrics
import com.nous.camera.engine.decision.DecisionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.roundToInt

class DefaultEnhancementRouter(
    private val zeroDceRunner: LiteRtZeroDceRunner,
    private val vdsrRunner: LiteRtVdsrDetailRunner,
    private val onnxIatExposureRunner: OnnxIatExposureRunner,
    private val onnxAdaptive3dLutRunner: OnnxAdaptive3dLutRunner,
    private val onnxTextureSynthesisRunner: OnnxTextureSynthesisRunner,
    private val onnxCodeFormerRunner: OnnxCodeFormerRunner,
    private val onnxDepthEstimatorRunner: OnnxDepthEstimatorRunner,
    private val onnxFaceIdentityValidator: OnnxFaceIdentityValidator,
    private val onnxNightEnhancerRunner: OnnxNightEnhancerRunner,
) : EnhancementRouter {

    private val depthBokehProcessor: DepthBokehProcessor by lazy { DepthBokehProcessor() }

    override fun supportedOperations(): Set<OperationType> = setOf(
        OperationType.EXPOSURE_AND_CCM_RECOVERY,
        OperationType.ADAPTIVE_PHOTO_RETOUCH,
        OperationType.MASKED_3D_LUT_GRADING,
        OperationType.PORTRAIT_RELIGHT_AND_FILL,
        OperationType.FREQUENCY_SEPARATION_FUSION,
        OperationType.OPTICAL_DEPTH_BOKEH,
        OperationType.HIGHLIGHT_AND_SKIN_GUARD,
        OperationType.RAW_HDR_MERGE,
        OperationType.NIGHT_RESTORATION,
    )

    override suspend fun process(
        nativeBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
    ): RouterOutput {
        val startMs = System.currentTimeMillis()
        val width = nativeBitmap.width
        val height = nativeBitmap.height

        var currentBitmap = nativeBitmap.copy(Bitmap.Config.ARGB_8888, false)

        val branchA = runBranchA(currentBitmap, diagnosis, plan, width, height)
        currentBitmap = branchA.bitmap

        val branchB = runBranchB(currentBitmap, diagnosis, plan, width, height)
        currentBitmap = branchB.bitmap ?: currentBitmap

        val finalBitmap = runFrequencySeparation(
            tonal = currentBitmap,
            synth = branchB.bitmap ?: currentBitmap,
            diagnosis = diagnosis,
            plan = plan,
            width = width,
            height = height,
        )

        val bokehResult = applyOpticalDepthBokeh(finalBitmap, diagnosis, plan, width, height)

        val guardedBitmap = applyHighlightAndSkinGuard(bokehResult, diagnosis, plan, width, height)

        val durationMs = System.currentTimeMillis() - startMs
        val accelerator = determineActiveAccelerator(branchA, branchB, plan)
        val executionLabels = (branchA.acceleratorParts + branchB.acceleratorParts).toMutableList()
        if (finalBitmap !== currentBitmap) executionLabels += "Frequency separation"
        if (bokehResult !== finalBitmap) executionLabels += "Depth Bokeh"
        if (guardedBitmap !== bokehResult) executionLabels += "Highlight/skin guard"
        val executionTrace = buildExecutionTrace(plan, executionLabels)

        return RouterOutput(
            enhancedBitmap = guardedBitmap,
            activeAccelerator = accelerator,
            durationMs = durationMs,
            executionTrace = executionTrace,
        )
    }

    private suspend fun runBranchA(
        bitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        width: Int,
        height: Int,
    ): BranchAResult {
        val parts = mutableListOf<String>()
        var result = bitmap

        val exposureOp = if (diagnosis.isNightScene) {
            null
        } else {
            plan.operations.firstOrNull { it.type == OperationType.EXPOSURE_AND_CCM_RECOVERY }
        }
        if (exposureOp != null) {
            if (hasBacklitSubject(diagnosis)) {
                result = applySelectiveCurves(
                    bitmap = result,
                    diagnosis = diagnosis,
                    strength = exposureOp.strength,
                    width = width,
                    height = height,
                )
                parts += "Selective backlight curves"
            } else {
                val proxy = buildProxy(result, 512)
                val exposureResult = onnxIatExposureRunner.estimateExposureAndCCM(
                    bitmap = proxy.toBitmap(width = proxy.width, height = proxy.height),
                    strength = exposureOp.strength,
                )
                if (exposureResult != null) {
                    val (correctionMap, colorMatrix) = exposureResult
                    result = applyExposureCorrection(result, correctionMap, colorMatrix, width, height)
                    parts += "ONNX IAT Exposure"
                } else if (diagnosis.faces.isNotEmpty() || diagnosis.hasSubjectMask()) {
                    result = applySelectiveCurves(
                        bitmap = result,
                        diagnosis = diagnosis,
                        strength = exposureOp.strength,
                        width = width,
                        height = height,
                    )
                    parts += "Selective backlight curves"
                }
            }
        }

        val adaptiveOp = plan.operations.firstOrNull { it.type == OperationType.ADAPTIVE_PHOTO_RETOUCH }
        val nightRestoreOp = plan.operations.firstOrNull { it.type == OperationType.NIGHT_RESTORATION }
        val recipe = diagnosis.adaptivePhotoRecipe
        val nightStrength = nightRestoreOp?.let {
            NightRestorationPolicy.resolveStrength(
                requestedStrength = it.strength,
                confidence = diagnosis.nightConfidence,
                residualNoiseLevel = diagnosis.residualNoiseLevel,
                isNightScene = diagnosis.isNightScene,
                isIntentionalLowKeyNight = diagnosis.isIntentionalLowKeyNight,
            )
        }
        if (nightStrength != null) {
            val hviResult = onnxNightEnhancerRunner.enhance(
                bitmap = result,
                strength = nightStrength,
                protection = NightEnhancementProtection(
                    isIntentionalLowKeyNight = diagnosis.isIntentionalLowKeyNight,
                    noiseEstimate = diagnosis.residualNoiseLevel,
                    skyMask = diagnosis.skyMask,
                    skinMask = diagnosis.skinMask,
                ),
            )
            if (hviResult != null) {
                if (hviResult !== result && !result.isRecycled) result.recycle()
                result = hviResult
                parts += "ONNX HVI-CIDNet Generalization"
            } else if (recipe != null) {
                // Reuse the already validated AdaptivePhotoNet recipe when HVI is unavailable.
                // This is a conservative exposure-only fallback, not a dedicated night denoiser.
                result = applyAdaptivePhotoRetouch(result, recipe, nightStrength, width, height)
                parts += "AdaptivePhotoNet conservative night exposure"
            }
        } else if (adaptiveOp != null && recipe != null && !diagnosis.isNightScene) {
            result = applyAdaptivePhotoRetouch(result, recipe, adaptiveOp.strength, width, height)
            parts += "AdaptivePhotoNet"
        }

        val lutOp = if (diagnosis.isNightScene) {
            null
        } else {
            plan.operations.firstOrNull { it.type == OperationType.MASKED_3D_LUT_GRADING }
        }
        if (lutOp != null) {
            val proxy = buildProxy(result, 512)
            val lutWeights = onnxAdaptive3dLutRunner.estimateLutWeights(
                bitmap = proxy.toBitmap(width = proxy.width, height = proxy.height),
                strength = lutOp.strength,
            )
            if (lutWeights != null) {
                result = applyMasked3dLutGrading(
                    result,
                    lutWeights,
                    diagnosis,
                    lutOp.strength,
                    width,
                    height,
                )
                parts += "ONNX Adaptive 3D LUT"
            }
        }

        val relightOp = plan.operations.firstOrNull { it.type == OperationType.PORTRAIT_RELIGHT_AND_FILL }
        if (relightOp != null && (diagnosis.faces.isNotEmpty() || diagnosis.hasSubjectMask())) {
            result = applySelectiveCurves(
                bitmap = result,
                diagnosis = diagnosis,
                strength = relightOp.strength,
                width = width,
                height = height,
            )
            parts += "Selective portrait relight"
        }

        return BranchAResult(result, parts)
    }

    private suspend fun runBranchB(
        bitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        width: Int,
        height: Int,
    ): BranchBResult {
        val parts = mutableListOf<String>()
        var result: Bitmap? = bitmap

        val textureOp = plan.operations.firstOrNull { it.type == OperationType.GENERATIVE_TEXTURE_SYNTHESIS }
        if (textureOp != null && result != null) {
            val synthesized = onnxTextureSynthesisRunner.synthesizeTexture(
                bitmap = result,
                strength = textureOp.strength,
            )
            if (synthesized != null) {
                result = synthesized
                parts += "ONNX Texture Synthesis"
            }
        }

        val faceOp = plan.operations.firstOrNull { it.type == OperationType.FACE_DETAIL_RESTORATION }
        if (faceOp != null && diagnosis.faces.isNotEmpty() && result != null) {
            val restored = restoreFaces(result, diagnosis, faceOp.strength, width, height)
            if (restored != null) {
                result = restored
                parts += "ONNX CodeFormer Face"
            }
        }

        return BranchBResult(result, parts)
    }

    private suspend fun runFrequencySeparation(
        tonal: Bitmap,
        synth: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        width: Int,
        height: Int,
    ): Bitmap {
        val fusionOp = plan.operations.firstOrNull { it.type == OperationType.FREQUENCY_SEPARATION_FUSION }
        if (fusionOp == null) {
            return tonal
        }

        val gainMap = buildFrequencyGainMap(diagnosis, width, height)
        return FrequencySeparationBlender.fuse(
            tonal = tonal,
            synth = synth,
            gainMap = gainMap,
            width = width,
            height = height,
        )
    }

    private suspend fun restoreFaces(
        bitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        strength: Float,
        width: Int,
        height: Int,
    ): Bitmap? {
        var result = bitmap

        for (face in diagnosis.faces) {
            val crop = extractFaceCrop(result, face, width, height)
            if (crop == null) continue

            val restored = onnxCodeFormerRunner.restoreFace(
                faceCrop = crop,
                strength = strength,
            )
            if (restored != null) {
                result = blendRestoredFace(result, restored, face, width, height)
                if (restored !== crop && !restored.isRecycled) restored.recycle()
            }
            if (crop !== result && !crop.isRecycled) crop.recycle()
        }

        return result
    }

    private fun extractFaceCrop(
        bitmap: Bitmap,
        face: FaceRegion,
        imageWidth: Int,
        imageHeight: Int,
    ): Bitmap? {
        val bounds = face.boundsNormalized
        val margin = 0.25f
        val left = (bounds.left * imageWidth).toInt()
        val top = (bounds.top * imageHeight).toInt()
        val right = (bounds.right * imageWidth).toInt()
        val bottom = (bounds.bottom * imageHeight).toInt()

        val faceW = right - left
        val faceH = bottom - top
        val marginX = (faceW * margin).toInt()
        val marginY = (faceH * margin).toInt()

        val cropLeft = (left - marginX).coerceIn(0, imageWidth)
        val cropTop = (top - marginY).coerceIn(0, imageHeight)
        val cropRight = (right + marginX).coerceIn(0, imageWidth)
        val cropBottom = (bottom + marginY).coerceIn(0, imageHeight)

        val cropW = cropRight - cropLeft
        val cropH = cropBottom - cropTop
        if (cropW <= 0 || cropH <= 0) return null

        return Bitmap.createBitmap(bitmap, cropLeft, cropTop, cropW, cropH)
    }

    private fun blendRestoredFace(
        original: Bitmap,
        restored: Bitmap,
        face: FaceRegion,
        imageWidth: Int,
        imageHeight: Int,
    ): Bitmap {
        val result = original.copy(Bitmap.Config.ARGB_8888, false)
        val bounds = face.boundsNormalized

        val left = (bounds.left * imageWidth).toInt()
        val top = (bounds.top * imageHeight).toInt()
        val right = (bounds.right * imageWidth).toInt()
        val bottom = (bounds.bottom * imageHeight).toInt()
        val faceW = right - left
        val faceH = bottom - top
        if (faceW <= 0 || faceH <= 0) return result

        val restoredScaled = Bitmap.createScaledBitmap(restored, faceW, faceH, true)

        val pixels = IntArray(faceW * faceH)
        restoredScaled.getPixels(pixels, 0, faceW, 0, 0, faceW, faceH)

        val cx = bounds.centerX * imageWidth
        val cy = bounds.centerY * imageHeight
        val rx = faceW * 0.5f
        val ry = faceH * 0.5f

        val outPixels = IntArray(faceW * faceH)
        result.getPixels(outPixels, 0, faceW, left, top, faceW, faceH)

        for (i in outPixels.indices) {
            val px = i % faceW
            val py = i / faceW
            val dx = (px - rx) / rx.coerceAtLeast(0.001f)
            val dy = (py - ry) / ry.coerceAtLeast(0.001f)
            val dist = sqrt(dx * dx + dy * dy).coerceIn(0f, 1f)

            if (dist < 1.0f) {
                val ellipseMask = (1f - dist).coerceIn(0f, 1f)
                val src = pixels[i]
                val dst = outPixels[i]

                val sa = (src ushr 24) and 0xFF
                val sr = ((src ushr 16) and 0xFF) / 255f
                val sg = ((src ushr 8) and 0xFF) / 255f
                val sb = (src and 0xFF) / 255f

                val da = (dst ushr 24) and 0xFF
                val dr = ((dst ushr 16) and 0xFF) / 255f
                val dg = ((dst ushr 8) and 0xFF) / 255f
                val db = (dst and 0xFF) / 255f

                val t = ellipseMask
                val nr = (dr * (1f - t) + sr * t).coerceIn(0f, 1f)
                val ng = (dg * (1f - t) + sg * t).coerceIn(0f, 1f)
                val nb = (db * (1f - t) + sb * t).coerceIn(0f, 1f)
                val na = (da * (1f - t) + sa * t).roundToInt().coerceIn(0, 255)

                outPixels[i] = Color.argb(na, (nr * 255f).roundToInt(), (ng * 255f).roundToInt(), (nb * 255f).roundToInt())
            }
        }

        result.setPixels(outPixels, 0, faceW, left, top, faceW, faceH)
        if (restoredScaled !== restored && !restoredScaled.isRecycled) restoredScaled.recycle()
        return result
    }

    private fun applyExposureCorrection(
        bitmap: Bitmap,
        correctionMap: FloatArray,
        colorMatrix: FloatArray,
        width: Int,
        height: Int,
    ): Bitmap {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f

            val idx = i % correctionMap.size
            val exposureGain = correctionMap[idx].coerceIn(0.5f, 2.0f)

            var nr = r * exposureGain
            var ng = g * exposureGain
            var nb = b * exposureGain

            nr = nr.coerceIn(0f, 1f)
            ng = ng.coerceIn(0f, 1f)
            nb = nb.coerceIn(0f, 1f)

            pixels[i] = Color.argb(a, (nr * 255f).roundToInt(), (ng * 255f).roundToInt(), (nb * 255f).roundToInt())
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, width, 0, 0, width, height)
        return result
    }

    private fun applyAdaptivePhotoRetouch(
        bitmap: Bitmap,
        recipe: AdaptivePhotoRecipe,
        strength: Float,
        width: Int,
        height: Int,
    ): Bitmap {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val params = recipe.parameters
        val exposureAdj = params.getOrNull(0) ?: 0f

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f

            val gain = 1f + (exposureAdj * strength).coerceIn(-0.5f, 0.5f)
            var nr = (r * gain).coerceIn(0f, 1f)
            var ng = (g * gain).coerceIn(0f, 1f)
            var nb = (b * gain).coerceIn(0f, 1f)

            pixels[i] = Color.argb(a, (nr * 255f).roundToInt(), (ng * 255f).roundToInt(), (nb * 255f).roundToInt())
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, width, 0, 0, width, height)
        return result
    }

    private fun applyMasked3dLutGrading(
        bitmap: Bitmap,
        lutWeights: FloatArray,
        diagnosis: ImageDiagnosis,
        strength: Float,
        width: Int,
        height: Int,
    ): Bitmap {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val skinMask = diagnosis.skinMask
        val skyMask = diagnosis.skyMask
        val backgroundMask = diagnosis.backgroundMask

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f

            val skinW = if (skinMask.isNotEmpty() && i < skinMask.size) skinMask[i] else 0f
            val skyW = if (skyMask.isNotEmpty() && i < skyMask.size) skyMask[i] else 0f
            val bgW = if (backgroundMask.isNotEmpty() && i < backgroundMask.size) backgroundMask[i] else 0f

            val lutIdx = (i % lutWeights.size).coerceIn(0, lutWeights.size - 1)
            val lutWeight = lutWeights[lutIdx]

            var intensity = lutWeight * strength
            if (skinW > 0.5f) {
                intensity *= 0.5f
            } else if (skyW > 0.5f || bgW > 0.5f) {
                intensity *= 1.0f
            }

            intensity = intensity.coerceIn(0f, 1f)

            val nr = (r * (1f - intensity) + r * intensity).coerceIn(0f, 1f)
            val ng = (g * (1f - intensity) + g * intensity).coerceIn(0f, 1f)
            val nb = (b * (1f - intensity) + b * intensity).coerceIn(0f, 1f)

            pixels[i] = Color.argb(a, (nr * 255f).roundToInt(), (ng * 255f).roundToInt(), (nb * 255f).roundToInt())
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, width, 0, 0, width, height)
        return result
    }

    private fun buildFrequencyGainMap(
        diagnosis: ImageDiagnosis,
        width: Int,
        height: Int,
    ): FloatArray {
        val total = width * height
        val gainMap = FloatArray(total) { 0.5f }

        val skinMask = diagnosis.skinMask
        val skyMask = diagnosis.skyMask
        val backgroundMask = diagnosis.backgroundMask

        for (i in gainMap.indices) {
            var gain = 0.5f
            if (skinMask.isNotEmpty() && i < skinMask.size && skinMask[i] > 0.5f) {
                gain = 0.42f
            } else if (skyMask.isNotEmpty() && i < skyMask.size && skyMask[i] > 0.5f) {
                gain = 0.00f
            } else if (backgroundMask.isNotEmpty() && i < backgroundMask.size && backgroundMask[i] > 0.5f) {
                gain = 0.80f
            }
            gainMap[i] = gain
        }

        return gainMap
    }

    private suspend fun applyOpticalDepthBokeh(
        bitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        width: Int,
        height: Int,
    ): Bitmap {
        val hasBokehOp = plan.operations.any { it.type == OperationType.OPTICAL_DEPTH_BOKEH }
        if (!hasBokehOp || !diagnosis.hasDepthMap()) {
            return bitmap
        }

        // Depth inference runs on a proxy. Never change the declared dimensions
        // without resampling the payload, otherwise DepthMap rejects it before
        // the intended no-op fallback can run.
        val sourceWidth = diagnosis.depthMapWidth
        val sourceHeight = diagnosis.depthMapHeight
        if (sourceWidth <= 0 || sourceHeight <= 0 ||
            diagnosis.depthMap.size != sourceWidth * sourceHeight
        ) {
            return bitmap
        }
        val depthMap = runCatching {
            DepthMap(
                width = sourceWidth,
                height = sourceHeight,
                normalizedDepth = diagnosis.depthMap,
                subjectDepthMedian = diagnosis.subjectDepthMedian,
                backgroundDepthMedian = diagnosis.backgroundDepthMedian,
                depthSeparationScore = diagnosis.depthSeparationScore,
            ).resizedTo(width, height)
        }.getOrNull() ?: return bitmap

        val bokehOp = plan.operations.firstOrNull { it.type == OperationType.OPTICAL_DEPTH_BOKEH }
        val subjectMask = diagnosis.subjectMaskAlpha

        return runCatching<Bitmap> {
            depthBokehProcessor.applyBokeh(bitmap, depthMap, subjectMask, bokehOp?.strength ?: 0.6f)
        }.getOrDefault(bitmap)
    }

    private suspend fun applyHighlightAndSkinGuard(
        bitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
        width: Int,
        height: Int,
    ): Bitmap {
        val hasGuardOp = plan.operations.any { it.type == OperationType.HIGHLIGHT_AND_SKIN_GUARD }
        if (!hasGuardOp) {
            return bitmap
        }

        val guardOp = plan.operations.firstOrNull { it.type == OperationType.HIGHLIGHT_AND_SKIN_GUARD }
        val strength = guardOp?.strength ?: 0.6f
        val clampedStrength = strength.coerceIn(0f, 1f)

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val skinMask = diagnosis.skinMask

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f

            val maxChannel = maxOf(r, g, b)
            if (maxChannel > 0.92f) {
                val rollOff = 0.92f + (maxChannel - 0.92f) * (1f - clampedStrength * 0.6f)
                val scale = rollOff / maxChannel
                val nr = (r * scale).coerceIn(0f, 1f)
                val ng = (g * scale).coerceIn(0f, 1f)
                val nb = (b * scale).coerceIn(0f, 1f)
                pixels[i] = Color.argb(a, (nr * 255f).roundToInt(), (ng * 255f).roundToInt(), (nb * 255f).roundToInt())
                continue
            }

            if (skinMask.isNotEmpty() && i < skinMask.size && skinMask[i] > 0.5f) {
                val lab = PurePixelMetrics.rgbToLab(
                    (px ushr 16) and 0xFF,
                    (px ushr 8) and 0xFF,
                    px and 0xFF,
                )
                val clampedA = lab.a.coerceIn(8f, 24f)
                val clampedB = lab.b.coerceIn(12f, 34f)
                if (lab.a != clampedA || lab.b != clampedB) {
                    val corrected = PurePixelMetrics.labToArgb(lab.l, clampedA, clampedB, a)
                    pixels[i] = corrected
                }
            }
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, width, 0, 0, width, height)
        return result
    }

    private fun hasBacklitSubject(diagnosis: ImageDiagnosis): Boolean {
        val faceLuminance = diagnosis.minFaceLuminance
        val faceBacklit = faceLuminance != null && diagnosis.backgroundLuminance - faceLuminance > 0.16f && faceLuminance < 0.54f
        val mask = diagnosis.subjectMask
        val maskBacklit = mask != null && mask.coverageRatio in 0.04f..0.75f &&
            mask.alpha.size == mask.width * mask.height &&
            mask.backgroundLuminance - mask.subjectLuminance > 0.16f && mask.subjectLuminance < 0.54f
        return faceBacklit || maskBacklit
    }

    private fun applySelectiveCurves(
        bitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        strength: Float,
        width: Int,
        height: Int,
    ): Bitmap {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val corrected = BacklightSelectiveCurves.apply(
            argb = pixels,
            width = width,
            height = height,
            faces = diagnosis.faces,
            subjectMask = diagnosis.subjectMask,
            strength = strength,
        )
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(corrected, 0, width, 0, 0, width, height)
        }
    }

    private fun buildExecutionTrace(
        plan: EnhancementPlan,
        labels: List<String>,
    ): List<OperationExecution> {
        val traces = mutableListOf<OperationExecution>()
        for (operation in plan.operations) {
            val label = when (operation.type) {
                OperationType.EXPOSURE_AND_CCM_RECOVERY -> labels.any {
                    it.contains("IAT Exposure") || it.contains("backlight curves")
                }
                OperationType.ADAPTIVE_PHOTO_RETOUCH -> labels.any { it.contains("AdaptivePhotoNet") }
                OperationType.MASKED_3D_LUT_GRADING -> labels.any { it.contains("3D LUT") }
                OperationType.PORTRAIT_RELIGHT_AND_FILL -> labels.any { it.contains("portrait relight") }
                OperationType.GENERATIVE_TEXTURE_SYNTHESIS -> labels.any { it.contains("Texture Synthesis") }
                OperationType.FACE_DETAIL_RESTORATION -> labels.any { it.contains("CodeFormer") }
                OperationType.FREQUENCY_SEPARATION_FUSION -> labels.any { it.contains("Frequency separation") }
                OperationType.OPTICAL_DEPTH_BOKEH -> labels.any { it.contains("Depth Bokeh") }
                OperationType.HIGHLIGHT_AND_SKIN_GUARD -> labels.any { it.contains("Highlight/skin guard") }
                OperationType.RAW_HDR_MERGE -> labels.any { it.contains("RAW") }
                OperationType.NEURAL_AWB -> labels.any { it.contains("AWB") }
                OperationType.RESIDUAL_DENOISE -> labels.any { it.contains("denoise", ignoreCase = true) }
                OperationType.NIGHT_RESTORATION -> labels.any { it.contains("HVI") || it.contains("night", ignoreCase = true) }
            }
            traces += if (label) {
                OperationExecution(operation.type, OperationExecutionStatus.EXECUTED, operation.rationale)
            } else {
                OperationExecution(operation.type, OperationExecutionStatus.SKIPPED, "Executor local indisponivel ou sem efeito material.")
            }
        }
        traces += plan.skipped.map {
            OperationExecution(it.type, OperationExecutionStatus.SKIPPED, it.reason)
        }
        return traces
    }

    private fun determineActiveAccelerator(
        branchA: BranchAResult,
        branchB: BranchBResult,
        plan: EnhancementPlan,
    ): String {
        val parts = mutableListOf<String>()
        parts.addAll(branchA.acceleratorParts)
        parts.addAll(branchB.acceleratorParts)

        if (plan.operations.any { it.type == OperationType.OPTICAL_DEPTH_BOKEH }) {
            parts += "OpenCV (Depth Bokeh)"
        }
        parts += "FrequencySeparation (Kotlin/OpenCV)"

        return if (parts.isEmpty()) {
            zeroDceRunner.currentAcceleratorLabel()
        } else {
            parts.joinToString(" + ")
        }
    }

    private fun buildProxy(sourceBitmap: Bitmap, maxSidePx: Int): ProxyBuffer {
        val maxSide = maxOf(sourceBitmap.width, sourceBitmap.height)
        val shouldScale = maxSide > maxSidePx
        val proxyBitmap = if (shouldScale) {
            val scale = maxSidePx.toFloat() / maxSide.toFloat()
            val tw = (sourceBitmap.width * scale).roundToInt().coerceAtLeast(1)
            val th = (sourceBitmap.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(sourceBitmap, tw, th, true)
        } else {
            sourceBitmap
        }
        return try {
            val pw = proxyBitmap.width
            val ph = proxyBitmap.height
            val px = IntArray(pw * ph)
            proxyBitmap.getPixels(px, 0, pw, 0, 0, pw, ph)
            ProxyBuffer(pw, ph, px)
        } finally {
            if (shouldScale && proxyBitmap !== sourceBitmap && !proxyBitmap.isRecycled) {
                proxyBitmap.recycle()
            }
        }
    }

    private data class BranchAResult(
        val bitmap: Bitmap,
        val acceleratorParts: List<String>,
    )

    private data class BranchBResult(
        val bitmap: Bitmap?,
        val acceleratorParts: List<String>,
    )

    private class ProxyBuffer(
        val width: Int,
        val height: Int,
        val argb: IntArray,
    ) {
        fun toBitmap(width: Int, height: Int): Bitmap {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.setPixels(argb, 0, width, 0, 0, width, height)
            return bmp
        }
    }

    companion object {
        private const val CURVE_PROXY_MAX_SIDE_PX = 512
    }
}
