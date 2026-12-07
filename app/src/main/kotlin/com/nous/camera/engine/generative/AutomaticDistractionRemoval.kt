package com.nous.camera.engine.generative

import android.graphics.Bitmap
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.SceneProfile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Inpaints one square RGB crop. The keep mask uses 255 for source and 0 for fill. */
fun interface MiganInpainter {
    fun inpaint(cropRgb: ByteArray, keepMask: ByteArray, side: Int): ByteArray?
}

data class RemovalCandidate internal constructor(
    val boundsNormalized: NormalizedRect,
    val confidence: Float,
    internal val maskWidth: Int,
    internal val maskHeight: Int,
    internal val mask: ByteArray,
    internal val sourceWidth: Int,
    internal val sourceHeight: Int,
) {
    init {
        require(maskWidth > 0 && maskHeight > 0 && mask.size == maskWidth * maskHeight)
        require(confidence in 0f..1f && sourceWidth > 0 && sourceHeight > 0)
    }
}

/**
 * Conservative, entirely local removal. Proposing is a small image-statistics pass; MI-GAN is
 * invoked only by [apply]. Ambiguous, central, subject-adjacent, and poorly supported regions
 * produce no candidate.
 */
class AutomaticDistractionRemoval(private val inpainter: MiganInpainter) {
    fun propose(
        source: Bitmap,
        diagnosis: ImageDiagnosis,
        protectedTextMask: ByteArray? = null,
    ): RemovalCandidate? {
        if (source.isRecycled || source.width < 96 || source.height < 96 || source.width.toLong() * source.height > MAX_SOURCE_PIXELS) return null
        if (diagnosis.isNightScene || diagnosis.isIntentionalLowKeyNight ||
            diagnosis.sceneProfile == SceneProfile.LOW_KEY_NIGHT ||
            diagnosis.sceneProfile == SceneProfile.LOW_LIGHT ||
            diagnosis.sceneProfile == SceneProfile.PORTRAIT_LOW_LIGHT
        ) return null
        if (diagnosis.width <= 0 || diagnosis.height <= 0) return null
        val validSubjectMask = diagnosis.subjectMask?.let {
            it.width == diagnosis.width && it.height == diagnosis.height && it.alpha.size == diagnosis.width * diagnosis.height
        } == true
        val validBackgroundMask = diagnosis.backgroundMask.size == diagnosis.width * diagnosis.height
        if (!validSubjectMask && !validBackgroundMask) return null
        if (diagnosis.faces.any { face -> !face.boundsNormalized.isValidNormalizedRect() }) return null
        if (protectedTextMask != null && protectedTextMask.size != diagnosis.width * diagnosis.height) return null

        val proxy = try { Bitmap.createScaledBitmap(source, GRID, GRID, true) } catch (_: Throwable) { return null }
        val pixels = IntArray(GRID * GRID)
        proxy.getPixels(pixels, 0, GRID, 0, 0, GRID, GRID)
        if (proxy !== source) proxy.recycle()
        val bg = FloatArray(GRID * GRID)
        val rgb = IntArray(GRID * GRID)
        for (gy in 0 until GRID) for (gx in 0 until GRID) {
            rgb[gy * GRID + gx] = pixels[gy * GRID + gx]
            val dx = ((gx + .5f) * diagnosis.width / GRID).toInt().coerceIn(0, diagnosis.width - 1)
            val dy = ((gy + .5f) * diagnosis.height / GRID).toInt().coerceIn(0, diagnosis.height - 1)
            val i = dy * diagnosis.width + dx
            val subject = if (validSubjectMask) diagnosis.subjectMask!!.alpha[i] else 1f - diagnosis.backgroundMask[i]
            val safeSubject = if (subject.isFinite()) subject.coerceIn(0f, 1f) else 1f
            val background = if (validBackgroundMask) min(diagnosis.backgroundMask[i], 1f - safeSubject) else 1f - safeSubject
            bg[gy * GRID + gx] = if (background.isFinite()) background.coerceIn(0f, 1f) else 0f
        }
        val protected = BooleanArray(GRID * GRID)
        diagnosis.faces.forEach { face ->
            markProtected(protected, face.boundsNormalized, .055f)
        }
        if (protectedTextMask != null) {
            for (gy in 0 until GRID) for (gx in 0 until GRID) {
                val sx = ((gx + .5f) * diagnosis.width / GRID).toInt().coerceIn(0, diagnosis.width - 1)
                val sy = ((gy + .5f) * diagnosis.height / GRID).toInt().coerceIn(0, diagnosis.height - 1)
                if (protectedTextMask[sy * diagnosis.width + sx].toInt() != 0) protected[gy * GRID + gx] = true
            }
        }
        return DistractionSignal.detect(rgb, bg, protected)?.let { found ->
            RemovalCandidate(
                boundsNormalized = NormalizedRect(found.left.toFloat() / GRID, found.top.toFloat() / GRID,
                    (found.right + 1f) / GRID, (found.bottom + 1f) / GRID),
                confidence = found.confidence,
                maskWidth = GRID,
                maskHeight = GRID,
                mask = found.mask,
                sourceWidth = source.width,
                sourceHeight = source.height,
            )
        }
    }

    /** Returns a new bitmap or null. Pixels outside the proposal mask are copied bit-for-bit. */
    fun apply(source: Bitmap, candidate: RemovalCandidate): Bitmap? {
        if (source.isRecycled || source.width != candidate.sourceWidth || source.height != candidate.sourceHeight) return null
        if (!candidate.boundsNormalized.isValidCrop() || candidate.confidence < MIN_CONFIDENCE) return null
        val crop = cropFor(candidate.boundsNormalized, source.width, source.height) ?: return null
        val rgb = ByteArray(MIGAN_SIDE * MIGAN_SIDE * 3)
        val keep = ByteArray(MIGAN_SIDE * MIGAN_SIDE) { 0xff.toByte() }
        val x0 = crop.left
        val y0 = crop.top
        val x1 = crop.right
        val y1 = crop.bottom
        val cropWidth = x1 - x0
        val cropHeight = y1 - y0
        if (cropWidth.toLong() * cropHeight > MAX_CROP_PIXELS) return null
        val originalCrop = IntArray(cropWidth * cropHeight)
        source.getPixels(originalCrop, 0, cropWidth, x0, y0, cropWidth, cropHeight)
        for (y in 0 until MIGAN_SIDE) for (x in 0 until MIGAN_SIDE) {
            val localX = ((x + .5f) * cropWidth / MIGAN_SIDE).toInt().coerceIn(0, cropWidth - 1)
            val localY = ((y + .5f) * cropHeight / MIGAN_SIDE).toInt().coerceIn(0, cropHeight - 1)
            val sx = x0 + localX
            val sy = y0 + localY
            val color = originalCrop[localY * cropWidth + localX]
            val p = y * MIGAN_SIDE + x
            rgb[p * 3] = (color shr 16).toByte()
            rgb[p * 3 + 1] = (color shr 8).toByte()
            rgb[p * 3 + 2] = color.toByte()
            val nx = (sx.toFloat() / source.width * candidate.maskWidth).toInt().coerceIn(0, candidate.maskWidth - 1)
            val ny = (sy.toFloat() / source.height * candidate.maskHeight).toInt().coerceIn(0, candidate.maskHeight - 1)
            if (candidate.mask[ny * candidate.maskWidth + nx].toInt() != 0) keep[p] = 0xff.toByte()
        }
        if (keep.none { it == 0.toByte() } || keep.count { it == 0.toByte() } > MIGAN_SIDE * MIGAN_SIDE * MAX_MASK_FRACTION) return null
        val result = try { inpainter.inpaint(rgb, keep, MIGAN_SIDE) } catch (_: Throwable) { null } ?: return null
        if (result.size != rgb.size) return null

        val fillMask = BooleanArray(cropWidth * cropHeight)
        for (y in y0 until y1) for (x in x0 until x1) {
            val nx = (x.toFloat() / source.width * candidate.maskWidth).toInt().coerceIn(0, candidate.maskWidth - 1)
            val ny = (y.toFloat() / source.height * candidate.maskHeight).toInt().coerceIn(0, candidate.maskHeight - 1)
            fillMask[(y - y0) * cropWidth + (x - x0)] = candidate.mask[ny * candidate.maskWidth + nx].toInt() == 0
        }
        val composedCrop = ExactMaskCompositor.compose(originalCrop, result, fillMask, cropWidth, cropHeight)
        val output = try { source.copy(Bitmap.Config.ARGB_8888, true) } catch (_: Throwable) { return null }
        for (row in 0 until cropHeight) {
            output.setPixels(composedCrop, row * cropWidth, cropWidth, x0, y0 + row, cropWidth, 1)
        }
        return output
    }

    private fun markProtected(target: BooleanArray, rect: NormalizedRect, padding: Float) {
        val left = ((rect.left - padding) * GRID).toInt().coerceIn(0, GRID - 1)
        val top = ((rect.top - padding) * GRID).toInt().coerceIn(0, GRID - 1)
        val right = ((rect.right + padding) * GRID).toInt().coerceIn(0, GRID - 1)
        val bottom = ((rect.bottom + padding) * GRID).toInt().coerceIn(0, GRID - 1)
        for (y in top..bottom) for (x in left..right) target[y * GRID + x] = true
    }

    private fun cropFor(rect: NormalizedRect, width: Int, height: Int): PixelCrop? {
        val objectWidth = rect.width * width
        val objectHeight = rect.height * height
        val objectSide = max(objectWidth, objectHeight)
        val side = max(objectSide * 3.2f, min(width, height) * .22f).toInt()
        val centerX = rect.centerX * width
        val centerY = rect.centerY * height
        val left = (centerX - side / 2f).toInt()
        val top = (centerY - side / 2f).toInt()
        val right = left + side
        val bottom = top + side
        if (left < 0 || top < 0 || right > width || bottom > height) return null
        if (rect.left * width - left < objectSide || right - rect.right * width < objectSide ||
            rect.top * height - top < objectSide || bottom - rect.bottom * height < objectSide
        ) return null
        return PixelCrop(left, top, right, bottom)
    }

    companion object {
        const val MIGAN_SIDE = 512
        private const val MAX_SOURCE_PIXELS = 16_000_000L
        private const val MAX_CROP_PIXELS = 4_000_000L
        private const val GRID = DistractionSignal.GRID
        private const val MIN_CONFIDENCE = .78f
        private const val MAX_MASK_FRACTION = .08f
    }

    private data class PixelCrop(val left: Int, val top: Int, val right: Int, val bottom: Int)
}

private fun NormalizedRect.isValidCrop(): Boolean = left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && width > 0f && height > 0f
private fun NormalizedRect.isValidNormalizedRect(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && right >= left && bottom >= top

internal object ExactMaskCompositor {
    fun compose(originalArgb: IntArray, generatedRgb: ByteArray, fillMask: BooleanArray, width: Int, height: Int): IntArray {
        require(width > 0 && height > 0)
        require(originalArgb.size == width * height && fillMask.size == width * height)
        require(generatedRgb.size == AutomaticDistractionRemoval.MIGAN_SIDE * AutomaticDistractionRemoval.MIGAN_SIDE * 3)
        val output = originalArgb.copyOf()
        val side = AutomaticDistractionRemoval.MIGAN_SIDE
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * width + x
            if (!fillMask[i]) continue
            val mx = ((x + .5f) * side / width).toInt().coerceIn(0, side - 1)
            val my = ((y + .5f) * side / height).toInt().coerceIn(0, side - 1)
            val q = (my * side + mx) * 3
            output[i] = (0xff shl 24) or ((generatedRgb[q].toInt() and 0xff) shl 16) or
                ((generatedRgb[q + 1].toInt() and 0xff) shl 8) or (generatedRgb[q + 2].toInt() and 0xff)
        }
        return output
    }
}

internal object DistractionSignal {
    const val GRID = 64
    data class Found(val left: Int, val top: Int, val right: Int, val bottom: Int, val confidence: Float, val mask: ByteArray)

    fun detect(rgb: IntArray, background: FloatArray, protected: BooleanArray): Found? {
        if (rgb.size != GRID * GRID || background.size != rgb.size || protected.size != rgb.size) return null
        val eligible = BooleanArray(rgb.size)
        for (y in 1 until GRID - 1) for (x in 1 until GRID - 1) {
            val i = y * GRID + x
            if (background[i] < .94f || protected[i]) continue
            val center = rgb[i]
            val lum = luminance(center)
            var maxDifference = 0f
            var edge = 0f
            for (dy in -1..1) for (dx in -1..1) if (dx != 0 || dy != 0) {
                val n = rgb[(y + dy) * GRID + x + dx]
                val d = colorDistance(center, n)
                maxDifference = max(maxDifference, d)
                edge += abs(lum - luminance(n))
            }
            edge /= 8f
            // High local chroma/luminance contrast plus a compact edge signal; flat sky/wall noise is ignored.
            eligible[i] = maxDifference > .31f && edge > .065f
        }
        val seen = BooleanArray(rgb.size)
        val candidates = ArrayList<Found>()
        for (start in eligible.indices) {
            if (!eligible[start] || seen[start]) continue
            val queue = IntArray(1024)
            var tail = 0
            var head = 0
            queue[tail++] = start
            seen[start] = true
            var left = GRID; var top = GRID; var right = 0; var bottom = 0
            while (head < tail) {
                val i = queue[head++]
                val x = i % GRID; val y = i / GRID
                left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 1 until GRID - 1 || ny !in 1 until GRID - 1) continue
                    val ni = ny * GRID + nx
                    if (eligible[ni] && !seen[ni] && tail < queue.size) { seen[ni] = true; queue[tail++] = ni }
                }
            }
            val boxW = right - left + 1; val boxH = bottom - top + 1
            val boxFraction = boxW.toFloat() * boxH / (GRID * GRID)
            val aspect = boxW.toFloat() / boxH
            val peripheral = left < 18 || right >= 46 || top < 12 || bottom >= 52
            if (tail < 5 || boxFraction !in .002f.. .075f || aspect !in .3f..3.3f || !peripheral) continue
            val safetyLeft = max(0, left - 1)
            val safetyTop = max(0, top - 1)
            val safetyRight = min(GRID - 1, right + 1)
            val safetyBottom = min(GRID - 1, bottom + 1)
            if ((safetyLeft..safetyRight).any { x ->
                (safetyTop..safetyBottom).any { y -> background[y * GRID + x] < .94f || protected[y * GRID + x] }
            }) continue
            val confidence = (.78f + min(.16f, (tail / (boxW * boxH.toFloat())) * .16f)).coerceAtMost(.94f)
            val mask = ByteArray(GRID * GRID) { 0xff.toByte() }
            // The connected contrast ring already encloses the object plus one context cell.
            // Use that checked bound directly: adding another dilation could cross into a subject.
            for (y in top..bottom) for (x in left..right) {
                mask[y * GRID + x] = 0
            }
            candidates += Found(left, top, right, bottom, confidence, mask)
        }
        return candidates.singleOrNull()
    }

    private fun luminance(c: Int): Float = ((c shr 16 and 255) * .2126f + (c shr 8 and 255) * .7152f + (c and 255) * .0722f) / 255f
    private fun colorDistance(a: Int, b: Int): Float {
        val dr = (a shr 16 and 255) - (b shr 16 and 255)
        val dg = (a shr 8 and 255) - (b shr 8 and 255)
        val db = (a and 255) - (b and 255)
        return kotlin.math.sqrt((dr * dr + dg * dg + db * db).toFloat()) / 441.673f
    }
}
