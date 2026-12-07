package com.nous.camera.engine

import com.nous.camera.engine.generative.RemovalCandidate
import kotlin.math.abs

/** Scores only the proposed fill mask and its unchanged local support, never global exposure. */
internal object LocalRemovalScoring {
    fun improvement(
        sourceArgb: IntArray,
        candidateArgb: IntArray,
        width: Int,
        height: Int,
        proposal: RemovalCandidate,
    ): Float? {
        if (width <= 0 || height <= 0 || sourceArgb.size != width * height || candidateArgb.size != sourceArgb.size) return null
        if (proposal.maskWidth <= 0 || proposal.maskHeight <= 0 || proposal.mask.size != proposal.maskWidth * proposal.maskHeight) return null
        var beforeError = 0.0
        var afterError = 0.0
        var supportCount = 0
        var changedCount = 0
        val fill = BooleanArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val index = y * width + x
            val mx = (x.toFloat() / width * proposal.maskWidth).toInt().coerceIn(0, proposal.maskWidth - 1)
            val my = (y.toFloat() / height * proposal.maskHeight).toInt().coerceIn(0, proposal.maskHeight - 1)
            fill[index] = isFillOrResamplingEdge(proposal, mx, my)
            if (!fill[index] && sourceArgb[index] != candidateArgb[index]) return null
            if (fill[index] && sourceArgb[index] != candidateArgb[index]) changedCount++
        }
        if (changedCount < MIN_CHANGED_PIXELS) return null

        for (y in 0 until height) for (x in 0 until width) {
            val index = y * width + x
            if (!fill[index] || sourceArgb[index] == candidateArgb[index]) continue
            var supportR = 0.0
            var supportG = 0.0
            var supportB = 0.0
            var neighbors = 0
            for (radius in 1..SUPPORT_RADIUS) {
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    if (maxOf(abs(dx), abs(dy)) != radius) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val neighborIndex = ny * width + nx
                    if (fill[neighborIndex]) continue
                    val color = sourceArgb[neighborIndex]
                    supportR += (color ushr 16) and 0xff
                    supportG += (color ushr 8) and 0xff
                    supportB += color and 0xff
                    neighbors++
                }
                if (neighbors > 0) break
            }
            if (neighbors == 0) continue
            val targetR = supportR / neighbors
            val targetG = supportG / neighbors
            val targetB = supportB / neighbors
            beforeError += colorDistance(sourceArgb[index], targetR, targetG, targetB)
            afterError += colorDistance(candidateArgb[index], targetR, targetG, targetB)
            supportCount++
        }
        if (supportCount < MIN_SUPPORTED_PIXELS || beforeError <= MIN_BASE_ERROR) return null
        val relativeImprovement = ((beforeError - afterError) / beforeError).toFloat()
        return relativeImprovement.takeIf { it >= MIN_RELATIVE_IMPROVEMENT }
    }

    private fun colorDistance(pixel: Int, r: Double, g: Double, b: Double): Double =
        abs(((pixel ushr 16) and 0xff) - r) +
            abs(((pixel ushr 8) and 0xff) - g) +
            abs((pixel and 0xff) - b)

    private fun isFillOrResamplingEdge(proposal: RemovalCandidate, x: Int, y: Int): Boolean {
        for (dy in -RESAMPLE_EDGE_ALLOWANCE..RESAMPLE_EDGE_ALLOWANCE) {
            for (dx in -RESAMPLE_EDGE_ALLOWANCE..RESAMPLE_EDGE_ALLOWANCE) {
                val mx = x + dx
                val my = y + dy
                if (mx !in 0 until proposal.maskWidth || my !in 0 until proposal.maskHeight) continue
                if (proposal.mask[my * proposal.maskWidth + mx].toInt() == 0) return true
            }
        }
        return false
    }

    const val MIN_RELATIVE_IMPROVEMENT = 0.15f
    private const val SUPPORT_RADIUS = 3
    private const val RESAMPLE_EDGE_ALLOWANCE = 1
    private const val MIN_CHANGED_PIXELS = 4
    private const val MIN_SUPPORTED_PIXELS = 4
    private const val MIN_BASE_ERROR = 12.0
}
