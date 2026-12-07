package com.nous.camera.engine

import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.SubjectMask
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/** Pure, diagnosis-conditioned objective for point-and-shoot selection. */
object AutomaticCandidateScoring {
    /** Higher is better; all competing candidates must use the same original frame. */
    fun objectiveScore(
        originalArgb: IntArray,
        candidateArgb: IntArray,
        width: Int,
        height: Int,
        diagnosis: ImageDiagnosis,
    ): Float? {
        if (width <= 0 || height <= 0 || originalArgb.size != width * height || candidateArgb.size != width * height) {
            return null
        }
        val original = measure(originalArgb, width, height, diagnosis)
        val candidate = measure(candidateArgb, width, height, diagnosis)
        if (isBacklit(diagnosis)) {
            val subjectTarget = (original.subjectMean + 0.16f).coerceAtMost(BACKLIT_SUBJECT_TARGET)
            val error = abs(candidate.subjectMean - subjectTarget) +
                abs(candidate.backgroundMean - diagnosis.backgroundLuminance) * 0.35f
            return -error - candidate.highlightClipRatio * 2.4f
        }
        val lowLight = diagnosis.isNightScene || diagnosis.isIntentionalLowKeyNight ||
            diagnosis.sceneProfile == com.nous.camera.core.model.SceneProfile.LOW_LIGHT ||
            diagnosis.sceneProfile == com.nous.camera.core.model.SceneProfile.PORTRAIT_LOW_LIGHT
        val targetMean = when {
            lowLight && !diagnosis.isIntentionalLowKeyNight && (diagnosis.meanLuminance < 0.38f || diagnosis.shadowClipRatio > 0.08f) ->
                (diagnosis.meanLuminance + LOW_LIGHT_LIFT_TARGET).coerceAtMost(0.44f)
            diagnosis.isIntentionalLowKeyNight -> diagnosis.meanLuminance
            !lowLight && diagnosis.meanLuminance < 0.42f -> (diagnosis.meanLuminance + GENERAL_LIFT_TARGET).coerceAtMost(0.58f)
            diagnosis.highlightClipRatio > 0.03f -> 0.72f
            else -> diagnosis.meanLuminance
        }
        return exposureScore(candidate, targetMean, lowLight, diagnosis)
    }

    fun isImprovement(
        originalArgb: IntArray,
        candidateArgb: IntArray,
        width: Int,
        height: Int,
        diagnosis: ImageDiagnosis,
    ): Boolean {
        if (width <= 0 || height <= 0 || originalArgb.size != width * height || candidateArgb.size != width * height) {
            return false
        }
        val original = measure(originalArgb, width, height, diagnosis)
        val candidate = measure(candidateArgb, width, height, diagnosis)

        // The quality gate checks structural fidelity. This final selection gate also
        // rejects a candidate that introduces visible clipping or high-frequency noise.
        val clipAllowance = maxOf(0.004f, original.highlightClipRatio * 0.15f)
        if (candidate.highlightClipRatio > original.highlightClipRatio + clipAllowance) return false
        val lowLight = diagnosis.isNightScene || diagnosis.isIntentionalLowKeyNight ||
            diagnosis.sceneProfile == com.nous.camera.core.model.SceneProfile.LOW_LIGHT ||
            diagnosis.sceneProfile == com.nous.camera.core.model.SceneProfile.PORTRAIT_LOW_LIGHT
        val clearlyNoisyBrightScene = !lowLight &&
            maxOf(diagnosis.noiseEstimate, diagnosis.residualNoiseLevel) >= BRIGHT_NOISE_THRESHOLD
        if (lowLight && candidate.highFrequencyNoise > original.highFrequencyNoise + MAX_LOW_LIGHT_NOISE_INCREASE) {
            return false
        }
        if (clearlyNoisyBrightScene &&
            (abs(candidate.mean - original.mean) > MAX_BRIGHT_RESTORATION_LUMA_DRIFT ||
                original.highFrequencyNoise - candidate.highFrequencyNoise < MIN_BRIGHT_NOISE_REDUCTION)
        ) return false

        if (isBacklit(diagnosis)) {
            val subjectGain = candidate.subjectMean - original.subjectMean
            val backgroundChange = abs(candidate.backgroundMean - original.backgroundMean)
            // Require actual subject legibility gain while holding the bright background.
            if (subjectGain < MIN_BACKLIT_SUBJECT_GAIN || backgroundChange > MAX_BACKLIT_BACKGROUND_CHANGE) return false
            val subjectTarget = (original.subjectMean + 0.16f).coerceAtMost(BACKLIT_SUBJECT_TARGET)
            val originalError = abs(original.subjectMean - subjectTarget) + abs(original.backgroundMean - diagnosis.backgroundLuminance) * 0.35f
            val candidateError = abs(candidate.subjectMean - subjectTarget) + abs(candidate.backgroundMean - diagnosis.backgroundLuminance) * 0.35f
            return originalError - candidateError > MIN_SCORE_GAIN
        }

        val targetMean = when {
            lowLight && !diagnosis.isIntentionalLowKeyNight && (diagnosis.meanLuminance < 0.38f || diagnosis.shadowClipRatio > 0.08f) ->
                (diagnosis.meanLuminance + LOW_LIGHT_LIFT_TARGET).coerceAtMost(0.44f)
            diagnosis.isIntentionalLowKeyNight -> diagnosis.meanLuminance
            !lowLight && diagnosis.meanLuminance < 0.42f -> (diagnosis.meanLuminance + GENERAL_LIFT_TARGET).coerceAtMost(0.58f)
            diagnosis.highlightClipRatio > 0.03f -> 0.72f
            else -> diagnosis.meanLuminance
        }
        val originalScore = exposureScore(original, targetMean, lowLight, diagnosis)
        val candidateScore = exposureScore(candidate, targetMean, lowLight, diagnosis)
        return candidateScore > originalScore + MIN_SCORE_GAIN
    }

    private fun exposureScore(metrics: Metrics, targetMean: Float, lowLight: Boolean, diagnosis: ImageDiagnosis): Float {
        val meanError = abs(metrics.mean - targetMean)
        val shadowTarget = if (lowLight && !diagnosis.isIntentionalLowKeyNight && (diagnosis.shadowClipRatio > 0.08f || diagnosis.p05Luminance < 0.06f)) {
            (diagnosis.p05Luminance + LOW_LIGHT_SHADOW_LIFT).coerceAtMost(0.18f)
        } else {
            diagnosis.p05Luminance
        }
        val shadowError = abs(metrics.p05 - shadowTarget)
        val highNoise = maxOf(diagnosis.noiseEstimate, diagnosis.residualNoiseLevel) >= BRIGHT_NOISE_THRESHOLD
        val noiseWeight = when {
            lowLight -> 0.8f
            highNoise -> 0.55f
            else -> 0.15f
        }
        return -(meanError * 0.7f + shadowError * if (lowLight) 0.45f else 0.20f) -
            metrics.highlightClipRatio * 2.4f - metrics.highFrequencyNoise * noiseWeight
    }

    private fun isBacklit(diagnosis: ImageDiagnosis): Boolean {
        val mask = diagnosis.subjectMask
        val validMask = mask != null && mask.coverageRatio in 0.04f..0.75f &&
            mask.alpha.size == mask.width * mask.height
        val maskBacklit = validMask && mask!!.backgroundLuminance - mask.subjectLuminance > 0.16f && mask.subjectLuminance < 0.54f
        val faceBacklit = diagnosis.minFaceLuminance?.let {
            diagnosis.backgroundLuminance - it > 0.16f && it < 0.54f
        } ?: false
        return maskBacklit || faceBacklit
    }

    private fun measure(pixels: IntArray, width: Int, height: Int, diagnosis: ImageDiagnosis): Metrics {
        val step = ceil(sqrt(pixels.size / MAX_SAMPLES.toDouble())).toInt().coerceAtLeast(1)
        val lumas = ArrayList<Float>((width / step + 1) * (height / step + 1))
        var total = 0f
        var clipCount = 0
        var subjectTotal = 0f
        var subjectWeightTotal = 0f
        var backgroundTotal = 0f
        var backgroundWeightTotal = 0f
        var noiseTotal = 0f
        var noiseCount = 0
        for (y in 0 until height step step) {
            for (x in 0 until width step step) {
                val luma = luma(pixels[y * width + x])
                lumas += luma
                total += luma
                if (luma >= 0.985f) clipCount++
                val subjectWeight = subjectWeight(diagnosis, x, y, width, height)
                if (subjectWeight > 0f) {
                    subjectTotal += luma * subjectWeight
                    subjectWeightTotal += subjectWeight
                } else {
                    backgroundTotal += luma
                    backgroundWeightTotal++
                }
                if (x > 0 && x + 1 < width && y > 0 && y + 1 < height) {
                    val center = luma(pixels[y * width + x])
                    val neighborMean = (luma(pixels[y * width + x - 1]) + luma(pixels[y * width + x + 1]) +
                        luma(pixels[(y - 1) * width + x]) + luma(pixels[(y + 1) * width + x])) * 0.25f
                    noiseTotal += abs(center - neighborMean)
                    noiseCount++
                }
            }
        }
        lumas.sort()
        val mean = total / lumas.size
        return Metrics(
            mean = mean,
            p05 = percentile(lumas, 0.05f),
            highlightClipRatio = clipCount.toFloat() / lumas.size,
            subjectMean = if (subjectWeightTotal > 0f) subjectTotal / subjectWeightTotal else mean,
            backgroundMean = if (backgroundWeightTotal > 0f) backgroundTotal / backgroundWeightTotal else mean,
            highFrequencyNoise = if (noiseCount > 0) noiseTotal / noiseCount else 0f,
        )
    }

    private fun subjectWeight(diagnosis: ImageDiagnosis, x: Int, y: Int, width: Int, height: Int): Float {
        val mask = diagnosis.subjectMask
        val maskWeight = if (mask != null && mask.width > 0 && mask.height > 0 && mask.alpha.size == mask.width * mask.height) {
            val sx = ((x + 0.5f) * mask.width / width).toInt().coerceIn(0, mask.width - 1)
            val sy = ((y + 0.5f) * mask.height / height).toInt().coerceIn(0, mask.height - 1)
            mask.alpha[sy * mask.width + sx].coerceIn(0f, 1f)
        } else 0f
        val nx = (x + 0.5f) / width
        val ny = (y + 0.5f) / height
        val faceWeight = diagnosis.faces.maxOfOrNull { face ->
            val box = face.boundsNormalized
            if (nx in box.left..box.right && ny in box.top..box.bottom) 1f else 0f
        } ?: 0f
        return maxOf(maskWeight, faceWeight)
    }

    private fun percentile(values: List<Float>, fraction: Float): Float =
        values[((values.size - 1) * fraction).toInt().coerceIn(0, values.lastIndex)]

    private fun luma(pixel: Int): Float {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
    }

    private data class Metrics(
        val mean: Float,
        val p05: Float,
        val highlightClipRatio: Float,
        val subjectMean: Float,
        val backgroundMean: Float,
        val highFrequencyNoise: Float,
    )

    private const val MAX_SAMPLES = 100_000
    private const val MIN_SCORE_GAIN = 0.005f
    private const val MIN_BACKLIT_SUBJECT_GAIN = 0.025f
    private const val MAX_BACKLIT_BACKGROUND_CHANGE = 0.035f
    private const val BACKLIT_SUBJECT_TARGET = 0.52f
    private const val LOW_LIGHT_LIFT_TARGET = 0.10f
    private const val LOW_LIGHT_SHADOW_LIFT = 0.06f
    private const val GENERAL_LIFT_TARGET = 0.12f
    private const val MAX_LOW_LIGHT_NOISE_INCREASE = 0.012f
    private const val BRIGHT_NOISE_THRESHOLD = 0.030f
    private const val MAX_BRIGHT_RESTORATION_LUMA_DRIFT = 0.025f
    private const val MIN_BRIGHT_NOISE_REDUCTION = 0.005f
}
