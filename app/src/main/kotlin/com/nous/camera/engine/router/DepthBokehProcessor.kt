package com.nous.camera.engine.router

import android.graphics.Bitmap
import com.nous.camera.core.model.DepthMap
import com.nous.camera.engine.analyzer.PurePixelMetrics
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Desfoque de profundidade guiado por [DepthMap] e opcionalmente por [subjectMask].
 *
 * Aplica um desfoque variavel multi-raio: regioes distantes (fundo) recebem
 * desfoque mais forte, regioes proximas ao sujeito sao preservadas.
 * Inclui realce suave de altas-luzes especulares no fundo (bokeh optico).
 *
 * OpenCV e opcional. Quando indisponível, usa implementacao Kotlin pura com
 * desfoque Gaussiano variavel por pixel.
 *
 * Todo o processamento ocorre em [Dispatchers.Default].
 */
class DepthBokehProcessor {

    private val openCvAttempted = AtomicBoolean(false)
    private val openCvAvailable = AtomicBoolean(false)

    /**
     * Aplica desfoque guiado por profundidade sobre [bitmap].
     *
     * @param depthMap mapa de profundidade normalizado [0f, 1f] (mesma resolucao que o bitmap).
     * @param subjectMask mascara opcional do sujeito [0f, 1f]; onde for 1f, nao desfoca.
     * @param strength forca geral do desfoque [0f, 1f].
     * @return bitmap com desfoque aplicado, ou o proprio bitmap se falhar.
     */
    suspend fun applyBokeh(
        bitmap: Bitmap,
        depthMap: DepthMap,
        subjectMask: FloatArray?,
        strength: Float,
    ): Bitmap = withContext(Dispatchers.Default) {
        require(depthMap.width == bitmap.width && depthMap.height == bitmap.height) {
            "DepthMap deve ter dimensoes iguais ao bitmap (${bitmap.width}x${bitmap.height})"
        }

        val clampedStrength = strength.coerceIn(0f, 1f)
        if (clampedStrength <= 0f) {
            return@withContext bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }

        val result = if (ensureOpenCvLoaded()) {
            tryApplyOpenCvBokeh(bitmap, depthMap, subjectMask, clampedStrength)
        } else {
            applyPureKotlinBokeh(bitmap, depthMap, subjectMask, clampedStrength)
        }

        result
    }

    private fun applyPureKotlinBokeh(
        bitmap: Bitmap,
        depthMap: DepthMap,
        subjectMask: FloatArray?,
        strength: Float,
    ): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        // Converte para float (0..1) em LAB
        val l = FloatArray(width * height)
        val a = FloatArray(width * height)
        val b = FloatArray(width * height)
        val alpha = IntArray(width * height)

        for (i in pixels.indices) {
            val px = pixels[i]
            alpha[i] = (px ushr 24) and 0xFF
            val lab = PurePixelMetrics.rgbToLab(
                (px ushr 16) and 0xFF,
                (px ushr 8) and 0xFF,
                px and 0xFF,
            )
            l[i] = lab.l
            a[i] = lab.a
            b[i] = lab.b
        }

        val depth = depthMap.normalizedDepth
        val resultL = FloatArray(width * height)
        val resultA = FloatArray(width * height)
        val resultB = FloatArray(width * height)

        // Raio maximo de desfoque em pixels (escala com a menor dimensoes)
        val maxRadius = (min(width, height) * 0.03f).roundToInt().coerceIn(3, 15)
        val radiusScale = maxRadius * strength

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                val subj = subjectMask?.getOrNull(idx) ?: 0f
                // Onde houver sujeito, nao aplica desfoque (preserva bordas de cabelo etc.)
                if (subj > 0.5f) {
                    resultL[idx] = l[idx]
                    resultA[idx] = a[idx]
                    resultB[idx] = b[idx]
                    continue
                }

                // Raio de desfoque proporcional a profundidade (mais distante = mais desfoque)
                val blurRadius = (depth[idx] * radiusScale).roundToInt().coerceIn(0, maxRadius)
                if (blurRadius == 0) {
                    resultL[idx] = l[idx]
                    resultA[idx] = a[idx]
                    resultB[idx] = b[idx]
                    continue
                }

                // Desfoque Gaussiano local (box blur aproximado por janela variavel)
                val r = blurRadius
                var sumL = 0f
                var sumA = 0f
                var sumB = 0f
                var count = 0
                for (dy in -r..r) {
                    val yy = (y + dy).coerceIn(0, height - 1)
                    val yRow = yy * width
                    for (dx in -r..r) {
                        val xx = (x + dx).coerceIn(0, width - 1)
                        val w = 1f / (1f + (dx * dx + dy * dy).toFloat() * 0.1f)
                        sumL += l[yRow + xx] * w
                        sumA += a[yRow + xx] * w
                        sumB += b[yRow + xx] * w
                        count += 1
                    }
                }
                val invCount = if (count > 0) 1f / count else 0f
                resultL[idx] = sumL * invCount
                resultA[idx] = sumA * invCount
                resultB[idx] = sumB * invCount
            }
        }

        // Realce suave de altas-luzes no fundo (bokeh especular leve)
        val lMax = l.maxOrNull() ?: 1f
        val highlightThreshold = lMax * 0.85f
        for (i in resultL.indices) {
            if (resultL[i] > highlightThreshold && depth[i] > 0.6f) {
                val boost = ((resultL[i] - highlightThreshold) / (lMax - highlightThreshold).coerceAtLeast(0.001f)) * 0.15f * strength
                resultL[i] = (resultL[i] + boost).coerceIn(0f, 100f)
            }
        }

        val outPixels = IntArray(width * height)
        for (i in outPixels.indices) {
            outPixels[i] = PurePixelMetrics.labToArgb(
                resultL[i],
                resultA[i],
                resultB[i],
                alpha[i],
            )
        }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(outPixels, 0, width, 0, 0, width, height)
        return result
    }

    private fun tryApplyOpenCvBokeh(
        bitmap: Bitmap,
        depthMap: DepthMap,
        subjectMask: FloatArray?,
        strength: Float,
    ): Bitmap {
        val width = bitmap.width
        val height = bitmap.height

        val rgbaMat = Mat()
        Utils.bitmapToMat(bitmap, rgbaMat)

        val rgbMat = Mat()
        Imgproc.cvtColor(rgbaMat, rgbMat, Imgproc.COLOR_RGBA2RGB)

        // Converte para float para processamento
        val rgbFloat = Mat()
        rgbMat.convertTo(rgbFloat, CvType.CV_32FC3)
        Core.divide(rgbFloat, Scalar.all(255.0), rgbFloat)

        val depth = depthMap.normalizedDepth
        val maxRadius = (min(width, height) * 0.03f).roundToInt().coerceIn(3, 15)
        val radiusScale = maxRadius * strength

        // Aplica desfoque Gaussiano global em float, depois mistura por profundidade
        val ksize = (maxRadius * 2 + 1).coerceIn(3, 31)
        val blurredFloat = Mat()
        Imgproc.GaussianBlur(
            rgbFloat,
            blurredFloat,
            Size(ksize.toDouble(), ksize.toDouble()),
            0.0,
        )

        // Cria mascara de profundidade como Mat float (1 canal)
        val depthMat = Mat(height, width, CvType.CV_32FC1)
        val depthData = FloatArray(width * height)
        for (i in depth.indices) {
            depthData[i] = depth[i]
        }
        depthMat.put(0, 0, depthData)

        // Expande mascara para 3 canais
        val depth3ch = Mat()
        Core.merge(mutableListOf(depthMat, depthMat, depthMat), depth3ch)

        // Aplica subject mask: onde subject > 0.5, profundidade vira 0 (sem desfoque no sujeito)
        if (subjectMask != null) {
            val invSubjectData = FloatArray(width * height)
            for (i in subjectMask.indices) {
                invSubjectData[i] = if (subjectMask[i] > 0.5f) 0.0f else 1.0f
            }
            val invSubjectMat = Mat(height, width, CvType.CV_32FC1)
            invSubjectMat.put(0, 0, invSubjectData)
            val invSubject3ch = Mat()
            Core.merge(mutableListOf(invSubjectMat, invSubjectMat, invSubjectMat), invSubject3ch)
            Core.multiply(depth3ch, invSubject3ch, depth3ch)
            invSubjectMat.release()
            invSubject3ch.release()
        }

        // Mistura: resultado = original * (1 - profundidade*forca) + blur * (profundidade*forca)
        val blurWeight = Mat()
        Core.multiply(depth3ch, Scalar.all(strength.toDouble()), blurWeight)

        val origWeight = Mat()
        val oneMat = Mat(height, width, CvType.CV_32FC3, Scalar.all(1.0))
        Core.subtract(oneMat, blurWeight, origWeight)

        val origScaled = Mat()
        val blurScaled = Mat()
        Core.multiply(rgbFloat, origWeight, origScaled)
        Core.multiply(blurredFloat, blurWeight, blurScaled)

        val resultFloat = Mat()
        Core.add(origScaled, blurScaled, resultFloat)

        // Converte de volta para 8UC3 e depois RGBA
        Core.multiply(resultFloat, Scalar.all(255.0), resultFloat)
        resultFloat.convertTo(resultFloat, CvType.CV_8UC3)

        val resultRgba = Mat()
        Imgproc.cvtColor(resultFloat, resultRgba, Imgproc.COLOR_RGB2RGBA)

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(resultRgba, result)

        rgbaMat.release()
        rgbMat.release()
        rgbFloat.release()
        blurredFloat.release()
        depthMat.release()
        depth3ch.release()
        blurWeight.release()
        oneMat.release()
        origWeight.release()
        origScaled.release()
        blurScaled.release()
        resultFloat.release()
        resultRgba.release()

        return result
    }

    private fun ensureOpenCvLoaded(): Boolean {
        if (!openCvAttempted.get()) {
            val loaded = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
            openCvAvailable.set(loaded)
            openCvAttempted.set(true)
        }
        return openCvAvailable.get()
    }
}
