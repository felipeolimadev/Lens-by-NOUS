package com.nous.camera.engine.router

import com.nous.camera.core.model.AdaptivePhotoRecipe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Applies the model's compact editing recipe to the original pixels without image synthesis. */
class AdaptivePhotoRetouchProcessor {

    fun apply(
        argb: IntArray,
        width: Int,
        height: Int,
        recipe: AdaptivePhotoRecipe,
        intensity: Float = 1f,
    ) {
        if (width <= 0 || height <= 0 || argb.size < width * height) return
        val amount = intensity.coerceIn(0f, 1f)
        if (amount <= 0f) return

        val curve = FloatArray(CURVE_SIZE) { index ->
            val x = index / (CURVE_SIZE - 1f)
            interpolateCurve(recipe, x, amount)
        }
        val exposure = 2f.pow(recipe[0].coerceIn(-2f, 2f) * amount)
        val temperature = recipe[1].coerceIn(-1f, 1f) * amount
        val tint = recipe[2].coerceIn(-1f, 1f) * amount
        val shadows = recipe[3].coerceIn(-1f, 1f) * amount * SHADOW_RANGE
        val highlights = recipe[4].coerceIn(-1f, 1f) * amount * HIGHLIGHT_RANGE
        val contrast = 1f + recipe[5].coerceIn(-1f, 1f) * amount * CONTRAST_RANGE
        val shadowTone = recipe[11].coerceIn(0f, 0.3f) * amount
        val highlightTone = recipe[12].coerceIn(0f, 0.3f) * amount
        val saturation = 1f + recipe[13].coerceIn(-1f, 1f) * amount
        val vibrance = recipe[14].coerceIn(-1f, 1f) * amount * VIBRANCE_RANGE
        val fade = recipe[15].coerceIn(0f, 1f) * amount * FADE_RANGE
        val vignette = recipe[16].coerceIn(0f, 1f) * amount * VIGNETTE_RANGE
        val centerX = (width - 1) * 0.5f
        val centerY = (height - 1) * 0.5f
        val radius = kotlin.math.sqrt(centerX * centerX + centerY * centerY).coerceAtLeast(1f)

        for (y in 0 until height) {
            val dy = (y - centerY) / radius
            for (x in 0 until width) {
                val index = y * width + x
                val pixel = argb[index]
                val alpha = pixel ushr 24
                val originalR = ((pixel ushr 16) and 0xFF) / 255f
                val originalG = ((pixel ushr 8) and 0xFF) / 255f
                val originalB = (pixel and 0xFF) / 255f
                var r = originalR * exposure * (1f + temperature * WHITE_BALANCE_RANGE + tint * TINT_RANGE)
                var g = originalG * exposure * (1f - tint * TINT_RANGE * 0.35f)
                var b = originalB * exposure * (1f - temperature * WHITE_BALANCE_RANGE + tint * TINT_RANGE)
                var luminance = luma(r, g, b).coerceIn(0f, 1f)
                r += shadows * (1f - luminance).pow(2f)
                g += shadows * (1f - luminance).pow(2f)
                b += shadows * (1f - luminance).pow(2f)
                luminance = luma(r, g, b).coerceIn(0f, 1f)
                r += highlights * luminance.pow(2f)
                g += highlights * luminance.pow(2f)
                b += highlights * luminance.pow(2f)

                r = (r - 0.5f) * contrast + 0.5f
                g = (g - 0.5f) * contrast + 0.5f
                b = (b - 0.5f) * contrast + 0.5f
                val preCurveLuma = luma(r, g, b).coerceIn(0f, 1f)
                val curvedLuma = curve[(preCurveLuma * (CURVE_SIZE - 1)).roundToInt().coerceIn(0, CURVE_SIZE - 1)]
                val curveRatio = if (preCurveLuma > 0.0001f) curvedLuma / preCurveLuma else 1f
                r *= curveRatio
                g *= curveRatio
                b *= curveRatio

                val postCurveLuma = luma(r, g, b).coerceIn(0f, 1f)
                val shadowWeight = (1f - postCurveLuma).pow(2f)
                val highlightWeight = postCurveLuma.pow(2f)
                val tone = shadowTone * shadowWeight + highlightTone * highlightWeight
                if (tone > 0f) {
                    val (sr, sg, sb) = toneRgb(
                        recipe[17],
                        recipe[18],
                    )
                    val (hr, hg, hb) = toneRgb(
                        recipe[19],
                        recipe[20],
                    )
                    r += (sr * shadowTone * shadowWeight + hr * highlightTone * highlightWeight) * TONE_MIX
                    g += (sg * shadowTone * shadowWeight + hg * highlightTone * highlightWeight) * TONE_MIX
                    b += (sb * shadowTone * shadowWeight + hb * highlightTone * highlightWeight) * TONE_MIX
                }

                val gray = luma(r, g, b)
                val chroma = maxOf(r, g, b) - minOf(r, g, b)
                val vibranceScale = 1f + vibrance * (1f - chroma.coerceIn(0f, 1f))
                val colorScale = saturation * vibranceScale
                r = gray + (r - gray) * colorScale
                g = gray + (g - gray) * colorScale
                b = gray + (b - gray) * colorScale
                r += fade * (1f - 2f * r)
                g += fade * (1f - 2f * g)
                b += fade * (1f - 2f * b)

                val dx = (x - centerX) / radius
                val radial = (dx * dx + dy * dy).coerceIn(0f, 1f)
                val vignetteScale = 1f - vignette * radial
                r = (r * vignetteScale).coerceIn(0f, 1f)
                g = (g * vignetteScale).coerceIn(0f, 1f)
                b = (b * vignetteScale).coerceIn(0f, 1f)

                // Keep a tiny neutral anchor when the predicted recipe is numerically near identity.
                val blendedR = originalR + (r - originalR) * amount
                val blendedG = originalG + (g - originalG) * amount
                val blendedB = originalB + (b - originalB) * amount
                argb[index] = (alpha shl 24) or
                    ((blendedR * 255f).roundToInt().coerceIn(0, 255) shl 16) or
                    ((blendedG * 255f).roundToInt().coerceIn(0, 255) shl 8) or
                    (blendedB * 255f).roundToInt().coerceIn(0, 255)
            }
        }
    }

    private fun interpolateCurve(recipe: AdaptivePhotoRecipe, x: Float, intensity: Float): Float {
        val segment = (x * (CURVE_POINTS - 1)).toInt().coerceIn(0, CURVE_POINTS - 2)
        val fraction = x * (CURVE_POINTS - 1) - segment
        val x0 = segment / (CURVE_POINTS - 1f)
        val x1 = (segment + 1) / (CURVE_POINTS - 1f)
        val y0 = recipe[6 + segment].coerceIn(0f, 1f)
        val y1 = recipe[6 + segment + 1].coerceIn(0f, 1f)
        val modelValue = y0 + (y1 - y0) * fraction
        return (x0 + (x1 - x0) * fraction) + (modelValue - (x0 + (x1 - x0) * fraction)) * intensity
    }

    private fun toneRgb(hueA: Float, hueB: Float): Triple<Float, Float, Float> {
        val hue = ((kotlin.math.atan2(hueA.toDouble(), hueB.toDouble()) / (2.0 * PI) + 1.0) % 1.0).toFloat()
        val h = hue * 6f
        val c = 0.62f
        val x = c * (1f - abs(h % 2f - 1f))
        val rgb = when (h.toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = 0.38f
        return Triple(rgb.first + m, rgb.second + m, rgb.third + m)
    }

    private fun luma(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

    private companion object {
        const val CURVE_SIZE = 1024
        const val CURVE_POINTS = 5
        const val SHADOW_RANGE = 0.20f
        const val HIGHLIGHT_RANGE = 0.16f
        const val CONTRAST_RANGE = 0.28f
        const val WHITE_BALANCE_RANGE = 0.10f
        const val TINT_RANGE = 0.04f
        const val VIBRANCE_RANGE = 0.28f
        const val FADE_RANGE = 0.08f
        const val VIGNETTE_RANGE = 0.20f
        const val TONE_MIX = 0.22f
    }
}
