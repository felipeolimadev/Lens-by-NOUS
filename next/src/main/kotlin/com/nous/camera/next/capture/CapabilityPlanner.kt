package com.nous.camera.next.capture

import com.nous.camera.next.imaging.Dimensions
import kotlin.math.abs

/** Pure policy: input is advertised characteristics, not a phone-model database.
 * A proposal is not proof of a working session. Memory estimates are conservative
 * planning heuristics, not actual HAL allocations or a guaranteed JPEG upper bound.
 */
internal object CapabilityPlanner {
    const val MIB = 1024L * 1024L
    const val MAX_JPEG_PAYLOAD = 32L * MIB

    data class Resources(val heapMax: Long, val heapUsed: Long, val systemAvailable: Long,
        val systemThreshold: Long, val lowMemory: Boolean) {
        init {
            require(heapMax > 0 && heapUsed >= 0 && systemAvailable >= 0 && systemThreshold >= 0)
        }
        val payloadBudget: Long get() {
            val heapHeadroom = (heapMax - heapUsed).coerceAtLeast(0)
            val systemHeadroom = (systemAvailable - systemThreshold).coerceAtLeast(0)
            val normal = minOf(MAX_JPEG_PAYLOAD, heapHeadroom / 4, systemHeadroom / 16)
            return if (lowMemory) normal / 2 else normal
        }
    }

    data class JpegPlan(val jpeg: Dimensions, val preview: Dimensions, val payloadBudget: Long)

    /** Choose advertised sizes only. Prefer larger stills, then matching preview aspect.
     * Reserve two estimated bytes per JPEG pixel; enforce actual compressed payload
     * at acquisition. Preview cap is a workload limit, scaled down under pressure.
     */
    fun jpegPlans(stills: List<Dimensions>, previews: List<Dimensions>, resources: Resources): List<JpegPlan> {
        val budget = resources.payloadBudget
        val previewCap = if (resources.lowMemory || budget < 8*MIB) 640L*480 else 1920L*1080
        val safePreviews = previews.distinct().filter { it.pixels <= previewCap }
        if (safePreviews.isEmpty() || budget <= 0) return emptyList()
        return stills.distinct().filter { it.pixels <= budget / 2 }
            .sortedWith(compareByDescending<Dimensions> { it.pixels }.thenByDescending { it.width })
            .mapNotNull { jpeg ->
                val aspect = jpeg.width.toDouble()/jpeg.height
                val preview = safePreviews.minWithOrNull(
                    compareBy<Dimensions> { abs(it.width.toDouble()/it.height - aspect) }
                        .thenByDescending { it.pixels }.thenByDescending { it.width }
                ) ?: return@mapNotNull null
                JpegPlan(jpeg,preview,budget)
            }
    }
}
