package com.nous.camera.engine.router

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.RouterOutput
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Modular computational photography router executing only operations approved by
 * [EnhancementPlan] in canonical order at native sensor resolution (<= 16 MP).
 */
class DefaultEnhancementRouter(
    private val zeroDceRunner: LiteRtZeroDceRunner,
    private val processor: NativeResolutionProcessor = NativeResolutionProcessor(),
    private val vdsrRunner: LiteRtVdsrDetailRunner? = null,
    private val adaptivePhotoRetouchProcessor: AdaptivePhotoRetouchProcessor = AdaptivePhotoRetouchProcessor(),
) : EnhancementRouter {

    override suspend fun process(
        nativeBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
    ): RouterOutput = withContext(Dispatchers.Default) {
        val startMs = SystemClock.elapsedRealtime()

        if (plan.isAlreadyBalanced || plan.operations.isEmpty()) {
            val cleanCopy = nativeBitmap.copy(Bitmap.Config.ARGB_8888, false)
            return@withContext RouterOutput(
                enhancedBitmap = cleanCopy,
                activeAccelerator = zeroDceRunner.currentAcceleratorLabel(),
                durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L),
            )
        }

        val width = nativeBitmap.width
        val height = nativeBitmap.height
        val workingBitmap = nativeBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val argb = IntArray(width * height)
        workingBitmap.getPixels(argb, 0, width, 0, 0, width, height)

        var activeAccelerator = zeroDceRunner.currentAcceleratorLabel()

        for (op in plan.operations) {
            when (op.type) {
                OperationType.ADAPTIVE_PHOTO_RETOUCH -> {
                    val recipe = diagnosis.adaptivePhotoRecipe
                    if (recipe != null) {
                        adaptivePhotoRetouchProcessor.apply(
                            argb = argb,
                            width = width,
                            height = height,
                            recipe = recipe,
                            intensity = op.strength,
                        )
                        activeAccelerator = "AdaptivePhotoNet ONNX Runtime CPU"
                    }
                }

                OperationType.EXPOSURE_CURVE_RECOVERY -> {
                    val isOverexposed = diagnosis.highlightClipRatio >= 0.04f ||
                        diagnosis.meanLuminance > 0.76f
                    val proxy = buildProxy(nativeBitmap, CURVE_PROXY_MAX_SIDE_PX)
                    val curveMaps = zeroDceRunner.estimateCurveMaps(
                        proxyArgb = proxy.argb,
                        proxyWidth = proxy.width,
                        proxyHeight = proxy.height,
                        strength = op.strength,
                        isOverexposed = isOverexposed,
                    )
                    activeAccelerator = curveMaps.activeAccelerator
                    processor.applyZeroDceCurveMaps(
                        argb = argb,
                        width = width,
                        height = height,
                        curveMaps = curveMaps,
                    )
                }

                OperationType.PORTRAIT_SELECTIVE_FILL -> {
                    processor.applyPortraitSelectiveFill(
                        argb = argb,
                        width = width,
                        height = height,
                        faces = diagnosis.faces,
                        strength = op.strength,
                        subjectMask = diagnosis.subjectMask,
                    )
                }

                OperationType.WHITE_BALANCE_NEUTRALIZATION -> {
                    processor.applyWhiteBalanceNeutralization(
                        argb = argb,
                        width = width,
                        height = height,
                        labMeanA = diagnosis.labMeanA,
                        labMeanB = diagnosis.labMeanB,
                        faces = diagnosis.faces,
                        strength = op.strength,
                    )
                }

                OperationType.LOCAL_CONTRAST_LAB_CLAHE -> {
                    processor.applyLabClahe(
                        workingBitmap = workingBitmap,
                        argb = argb,
                        width = width,
                        height = height,
                        strength = op.strength,
                    )
                }

                OperationType.TONAL_S_CURVE_AND_PRESENCE -> {
                    processor.applyTonalSCurveAndPresence(
                        argb = argb,
                        width = width,
                        height = height,
                        strength = op.strength,
                        subjectMask = diagnosis.subjectMask,
                    )
                }

                OperationType.SELECTIVE_COLOR_VIBRANCE -> {
                    processor.applySelectiveColorVibrance(
                        argb = argb,
                        width = width,
                        height = height,
                        faces = diagnosis.faces,
                        strength = op.strength,
                    )
                }

                OperationType.SHADOW_CHROMA_DENOISE -> {
                    processor.applyShadowChromaDenoise(
                        argb = argb,
                        width = width,
                        height = height,
                        strength = op.strength,
                    )
                }

                OperationType.OPTICAL_MICRO_SHARPEN -> {
                    val vdsrResidual = if (vdsrRunner != null) {
                        workingBitmap.setPixels(argb, 0, width, 0, 0, width, height)
                        val vdsrProxy = buildProxy(workingBitmap, VDSR_PROXY_MAX_SIDE_PX)
                        vdsrRunner.estimateDetailResidual256(
                            proxyArgb = vdsrProxy.argb,
                            proxyWidth = vdsrProxy.width,
                            proxyHeight = vdsrProxy.height,
                        )
                    } else {
                        null
                    }
                    if (vdsrResidual != null) {
                        val vdsrLabel = vdsrRunner?.currentAcceleratorLabel()
                        if (!vdsrLabel.isNullOrBlank() && !activeAccelerator.contains(vdsrLabel)) {
                            activeAccelerator = "$activeAccelerator + $vdsrLabel"
                        }
                    }
                    processor.applyOpticalMicroSharpen(
                        argb = argb,
                        width = width,
                        height = height,
                        strength = op.strength,
                        vdsrResidual256 = vdsrResidual,
                    )
                }
            }
        }

        workingBitmap.setPixels(argb, 0, width, 0, 0, width, height)
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

        RouterOutput(
            enhancedBitmap = workingBitmap,
            activeAccelerator = activeAccelerator,
            durationMs = elapsedMs,
        )
    }

    private fun buildProxy(sourceBitmap: Bitmap, maxSidePx: Int): ProxyBuffer {
        val maxSide = max(sourceBitmap.width, sourceBitmap.height)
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

    private class ProxyBuffer(
        val width: Int,
        val height: Int,
        val argb: IntArray,
    )

    companion object {
        private const val CURVE_PROXY_MAX_SIDE_PX = 512
        private const val VDSR_PROXY_MAX_SIDE_PX = 256
    }
}
