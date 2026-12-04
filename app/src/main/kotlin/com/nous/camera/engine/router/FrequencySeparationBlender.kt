package com.nous.camera.engine.router

import android.graphics.Bitmap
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
 * Fusao por separacao de frequencias entre o ramo tonal (baixa frequencia)
 * e o ramo sintetizado (alta frequencia), usando um gainMap espacial por pixel.
 *
 * Fluxo:
 * 1. Converte ambas as imagens para float32 (CV_32FC3).
 * 2. Baixa frequencia do tonal: L_tonal = GaussianBlur(I_tonal, sigma=3.5).
 * 3. Alta frequencia do synth: H_synth = I_synth - GaussianBlur(I_synth, sigma=3.5).
 * 4. Reconstrucao: I_fused = L_tonal + G(x,y) * H_synth.
 * 5. Retorna Bitmap ARGB_8888.
 *
 * OpenCV e opcional. Quando indisponível, usa implementacao Kotlin pura com
 * convolucao Gaussiana separavel e blend pixel a pixel.
 */
object FrequencySeparationBlender {

    private val openCvAttempted = AtomicBoolean(false)
    private val openCvAvailable = AtomicBoolean(false)

    /**
     * Funde [tonal] (âncora de baixa frequencia) com [synth] (alta frequencia)
     * usando [gainMap] com valores [0f, 1f] por pixel.
     */
    suspend fun fuse(
        tonal: Bitmap,
        synth: Bitmap,
        gainMap: FloatArray,
        width: Int,
        height: Int,
    ): Bitmap = withContext(Dispatchers.Default) {
        require(tonal.width == width && tonal.height == height) {
            "tonal deve ter dimensoes $width x $height"
        }
        require(synth.width == width && synth.height == height) {
            "synth deve ter dimensoes $width x $height"
        }
        require(gainMap.size == width * height) {
            "gainMap deve conter width * height elementos"
        }

        val result = if (ensureOpenCvLoaded()) {
            tryApplyOpenCvFrequencySeparation(tonal, synth, gainMap, width, height)
        } else {
            applyPureKotlinFrequencySeparation(tonal, synth, gainMap, width, height)
        }

        result
    }

    private fun applyPureKotlinFrequencySeparation(
        tonal: Bitmap,
        synth: Bitmap,
        gainMap: FloatArray,
        width: Int,
        height: Int,
    ): Bitmap {
        val tonalPixels = IntArray(width * height)
        val synthPixels = IntArray(width * height)
        tonal.getPixels(tonalPixels, 0, width, 0, 0, width, height)
        synth.getPixels(synthPixels, 0, width, 0, 0, width, height)

        // Converte para float (0..1) em LAB para operar no canal L com seguranca
        val tonalL = FloatArray(width * height)
        val tonalA = FloatArray(width * height)
        val tonalB = FloatArray(width * height)
        val synthL = FloatArray(width * height)
        val synthA = FloatArray(width * height)
        val synthB = FloatArray(width * height)

        for (i in tonalPixels.indices) {
            val tp = tonalPixels[i]
            val labT = PurePixelMetrics.rgbToLab(
                (tp ushr 16) and 0xFF,
                (tp ushr 8) and 0xFF,
                tp and 0xFF,
            )
            tonalL[i] = labT.l
            tonalA[i] = labT.a
            tonalB[i] = labT.b

            val sp = synthPixels[i]
            val labS = PurePixelMetrics.rgbToLab(
                (sp ushr 16) and 0xFF,
                (sp ushr 8) and 0xFF,
                sp and 0xFF,
            )
            synthL[i] = labS.l
            synthA[i] = labS.a
            synthB[i] = labS.b
        }

        // Sigma = 3.5 -> raio do kernel ~ 3*sigma = 10 (arredondado para ímpar)
        val kernelSize = 11
        val sigma = 3.5f
        val kernel = buildGaussianKernel(kernelSize, sigma)

        // Baixa frequencia do tonal (blur)
        val tonalLblurred = separableGaussianBlur(tonalL, width, height, kernel)
        val tonalAblurred = separableGaussianBlur(tonalA, width, height, kernel)
        val tonalBblurred = separableGaussianBlur(tonalB, width, height, kernel)

        // Alta frequencia do synth (original - blur)
        val synthLblurred = separableGaussianBlur(synthL, width, height, kernel)
        val synthAblurred = separableGaussianBlur(synthA, width, height, kernel)
        val synthBblurred = separableGaussianBlur(synthB, width, height, kernel)

        val fusedL = FloatArray(width * height)
        val fusedA = FloatArray(width * height)
        val fusedB = FloatArray(width * height)

        for (i in 0 until (width * height)) {
            val g = gainMap[i].coerceIn(0f, 1f)
            // I_fused = L_tonal + G * H_synth
            fusedL[i] = (tonalLblurred[i] + g * (synthL[i] - synthLblurred[i])).coerceIn(0f, 100f)
            fusedA[i] = (tonalAblurred[i] + g * (synthA[i] - synthAblurred[i])).coerceIn(-128f, 127f)
            fusedB[i] = (tonalBblurred[i] + g * (synthB[i] - synthBblurred[i])).coerceIn(-128f, 127f)
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val outPixels = IntArray(width * height)
        for (i in outPixels.indices) {
            val a = (tonalPixels[i] ushr 24) and 0xFF
            outPixels[i] = PurePixelMetrics.labToArgb(fusedL[i], fusedA[i], fusedB[i], a)
        }
        result.setPixels(outPixels, 0, width, 0, 0, width, height)
        return result
    }

    private fun tryApplyOpenCvFrequencySeparation(
        tonal: Bitmap,
        synth: Bitmap,
        gainMap: FloatArray,
        width: Int,
        height: Int,
    ): Bitmap {
        val tonalMat = Mat()
        val synthMat = Mat()
        val tonalRgb = Mat()
        val synthRgb = Mat()
        Utils.bitmapToMat(tonal, tonalMat)
        Utils.bitmapToMat(synth, synthMat)

        // bitmapToMat produz BGRA (4 canais); o gainMap é RGB (3 canais).
        // Remova alpha e normalize a ordem dos canais antes das operações por pixel.
        Imgproc.cvtColor(tonalMat, tonalRgb, Imgproc.COLOR_RGBA2RGB)
        Imgproc.cvtColor(synthMat, synthRgb, Imgproc.COLOR_RGBA2RGB)

        val tonalFloat = Mat()
        val synthFloat = Mat()
        tonalRgb.convertTo(tonalFloat, CvType.CV_32FC3)
        synthRgb.convertTo(synthFloat, CvType.CV_32FC3)

        // Normaliza para [0,1]
        Core.divide(tonalFloat, Scalar.all(255.0), tonalFloat)
        Core.divide(synthFloat, Scalar.all(255.0), synthFloat)

        // Gaussian blur sigma=3.5 -> ksize ~ 2*ceil(3*sigma)+1 = 22 (usamos 21 para ímpar)
        val ksize = 21
        val tonalLow = Mat()
        val synthLow = Mat()
        Imgproc.GaussianBlur(tonalFloat, tonalLow, Size(ksize.toDouble(), ksize.toDouble()), 3.5)
        Imgproc.GaussianBlur(synthFloat, synthLow, Size(ksize.toDouble(), ksize.toDouble()), 3.5)

        // H_synth = synth - synthLow
        val synthHigh = Mat()
        Core.subtract(synthFloat, synthLow, synthHigh)

        // I_fused = tonalLow + gainMap * synthHigh
        // Divide o gainMap em 3 canais para multiplicacao por pixel
        val gainMat = Mat(height, width, CvType.CV_32FC1)
        gainMat.put(0, 0, gainMap)
        val gain3ch = Mat()
        Core.merge(mutableListOf(gainMat, gainMat, gainMat), gain3ch)

        val fused = Mat()
        Core.multiply(synthHigh, gain3ch, fused)
        Core.add(tonalLow, fused, fused)

        // Converte de volta para [0,255] e para 8UC4
        Core.multiply(fused, Scalar.all(255.0), fused)
        fused.convertTo(fused, CvType.CV_8UC3)

        val rgbaMat = Mat()
        Imgproc.cvtColor(fused, rgbaMat, Imgproc.COLOR_RGB2RGBA)

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgbaMat, result)

        // Libera recursos OpenCV
        tonalMat.release()
        synthMat.release()
        tonalRgb.release()
        synthRgb.release()
        tonalFloat.release()
        synthFloat.release()
        tonalLow.release()
        synthLow.release()
        synthHigh.release()
        gainMat.release()
        gain3ch.release()
        fused.release()
        rgbaMat.release()

        return result
    }

    private fun buildGaussianKernel(size: Int, sigma: Float): FloatArray {
        require(size % 2 == 1) { "tamanho do kernel deve ser impar" }
        val radius = size / 2
        val kernel = FloatArray(size)
        val twoSigmaSq = 2f * sigma * sigma
        var sum = 0f
        for (i in 0 until size) {
            val x = i - radius
            val v = (kotlin.math.exp(-(x * x) / twoSigmaSq)).toFloat()
            kernel[i] = v
            sum += v
        }
        // Normaliza para soma = 1
        for (i in kernel.indices) {
            kernel[i] /= sum
        }
        return kernel
    }

    private fun separableGaussianBlur(
        input: FloatArray,
        width: Int,
        height: Int,
        kernel: FloatArray,
    ): FloatArray {
        val radius = kernel.size / 2
        val temp = FloatArray(width * height)
        val output = FloatArray(width * height)

        // Passagem horizontal
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var acc = 0f
                for (k in 0 until kernel.size) {
                    val xi = (x + k - radius).coerceIn(0, width - 1)
                    acc += input[row + xi] * kernel[k]
                }
                temp[row + x] = acc
            }
        }

        // Passagem vertical
        for (x in 0 until width) {
            for (y in 0 until height) {
                var acc = 0f
                for (k in 0 until kernel.size) {
                    val yi = (y + k - radius).coerceIn(0, height - 1)
                    acc += temp[yi * width + x] * kernel[k]
                }
                output[y * width + x] = acc
            }
        }

        return output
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
