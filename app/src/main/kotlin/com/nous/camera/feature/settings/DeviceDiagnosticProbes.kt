package com.nous.camera.feature.settings

import android.content.Context
import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import com.nous.camera.di.AppContainer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

internal object DeviceDiagnosticProbes {
    suspend fun extensions(context: Context): JSONObject = withContext(Dispatchers.IO) {
        val provider = ProcessCameraProvider.getInstance(context).get(15, TimeUnit.SECONDS)
        val manager = ExtensionsManager.getInstanceAsync(context, provider).get(15, TimeUnit.SECONDS)
        JSONObject().apply {
            put("camerax_version", "1.5.1")
            put("status", "queried_not_bound")
            for ((name, selector) in listOf("back" to CameraSelector.DEFAULT_BACK_CAMERA,
                "front" to CameraSelector.DEFAULT_FRONT_CAMERA)) {
                put(name, JSONObject().apply {
                    put("camera_present", provider.hasCamera(selector))
                    for ((label, mode) in listOf("hdr" to ExtensionMode.HDR, "night" to ExtensionMode.NIGHT,
                        "auto" to ExtensionMode.AUTO, "bokeh" to ExtensionMode.BOKEH,
                        "face_retouch" to ExtensionMode.FACE_RETOUCH)) {
                        put(label, try { manager.isExtensionAvailable(selector, mode) }
                            catch (e: Exception) { "error:" + e.javaClass.simpleName })
                    }
                })
            }
        }
    }

    /** Synthetic pixels only. Sequential, bounded probes, no camera binding or downloads. */
    suspend fun benchmark(container: AppContainer): JSONObject = withContext(Dispatchers.Default) {
        val side = 256
        val pixels = IntArray(side * side) { i ->
            val x = i % side
            val y = i / side
            val v = (15 + x * 65 / side + ((x xor y) and 7)).coerceIn(0, 255)
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        val results = JSONObject()
        try {
            results.put("input", "synthetic_dark_pattern_256x256")
            results.put("zero_dce", measure {
                val r = container.zeroDceRunner.estimateCurveMaps(pixels, side, side, 0.4f, false)
                JSONObject().put("executor", r.activeAccelerator).put("inference_ms", r.inferenceDurationMs)
                    .put("status", if (r.activeAccelerator.contains("LiteRT", true)) "neural_output" else "analytical_fallback")
            })
            container.zeroDceRunner.invalidateLoadedModel()
            results.put("pss_after_zero_dce_release_kb", Debug.getPss())
            results.put("adaptive_photo_net", measure {
                val r = container.adaptivePhotoNetRunner.estimateRecipeWithTrace(bitmap, false)
                JSONObject().put("status", r.status).put("inference_ms", r.durationMs)
                    .put("recipe_present", r.recipe != null)
            })
            container.adaptivePhotoNetRunner.invalidateLoadedModel()
            results.put("pss_after_adaptive_release_kb", Debug.getPss())
            results.put("hvi_cidnet", measure {
                if (!container.onnxNightEnhancerRunner.isAvailable()) JSONObject().put("status", "unavailable")
                else {
                    val r = container.onnxNightEnhancerRunner.enhance(bitmap, 0.35f)
                    try { JSONObject().put("status", if (r == null) "no_result" else "output_returned") }
                    finally { if (r != null && r !== bitmap && !r.isRecycled) r.recycle() }
                }
            })
            container.onnxNightEnhancerRunner.invalidateLoadedModel()
            results.put("pss_after_hvi_release_kb", Debug.getPss())
            results.put("subject_segmenter", measure {
                val r = container.subjectSegmenter.segmentSubject(pixels, side, side, emptyList())
                JSONObject().put("status", if (r == null) "no_mask_on_synthetic_input" else "mask_returned")
                    .put("coverage", r?.coverageRatio?.toDouble() ?: JSONObject.NULL)
                    .put("note", "Mask output does not prove neural inference or segmentation accuracy.")
            })
            container.subjectSegmenter.releaseSession()
            results.put("pss_after_segmenter_release_kb", Debug.getPss())
            results.put("status", "completed")
            results
        } finally {
            bitmap.recycle()
            withContext(kotlinx.coroutines.NonCancellable) {
                container.zeroDceRunner.invalidateLoadedModel()
                container.adaptivePhotoNetRunner.invalidateLoadedModel()
                container.onnxNightEnhancerRunner.invalidateLoadedModel()
                container.subjectSegmenter.releaseSession()
            }
        }
    }

    private suspend fun measure(block: suspend () -> JSONObject): JSONArray {
        val attempts = JSONArray()
        repeat(3) { index ->
            coroutineContext.ensureActive()
            val start = SystemClock.elapsedRealtime()
            val sample = try { block() }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { JSONObject().put("status", "failed").put("error_type", e.javaClass.simpleName) }
            sample.put("attempt", index + 1)
            sample.put("wall_ms", SystemClock.elapsedRealtime() - start)
            sample.put("pss_after_kb", Debug.getPss())
            attempts.put(sample)
        }
        return attempts
    }
}
