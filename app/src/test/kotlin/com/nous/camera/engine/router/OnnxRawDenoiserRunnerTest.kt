package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class OnnxRawDenoiserRunnerTest {
    @Test
    fun positions_use512TilesAndKeepAtLeastTheRequestedOverlap() {
        assertThat(NafTiling.positions(512)).containsExactly(0).inOrder()
        assertThat(NafTiling.positions(1024)).containsExactly(0, 480, 512).inOrder()
        assertThat(NafTiling.positions(1000)).containsExactly(0, 480, 488).inOrder()
    }

    @Test
    fun stitching_normalizesComplementaryFeatheringWithoutSeams() {
        val width = 1000
        val height = 600
        val accumulator = FloatArray(width * height * 3)
        val weights = FloatArray(width * height)
        val tile = FloatArray(3 * OnnxRawDenoiserRunner.TILE_SIDE * OnnxRawDenoiserRunner.TILE_SIDE) { 0.5f }

        for (top in NafTiling.positions(height)) {
            for (left in NafTiling.positions(width)) {
                NafStitching.accumulateTile(width, height, left, top, tile, accumulator, weights)
            }
        }

        val output = NafStitching.normalize(accumulator, weights)

        assertThat(output).isNotNull()
        assertThat(output!!.all { it == 0.5f }).isTrue()
        assertThat(weights.all { it > 0f && it.isFinite() }).isTrue()
    }

    @Test
    fun memoryBudget_includesAccumulatorWeightsAndTileBuffers() {
        assertThat(
            OnnxRawDenoiserRunner.workingSetBytes(20_000_000L),
        ).isGreaterThan(OnnxRawDenoiserRunner.MAX_WORKING_BYTES)
        assertThat(
            OnnxRawDenoiserRunner.workingSetBytes(1_000_000L),
        ).isLessThan(OnnxRawDenoiserRunner.MAX_WORKING_BYTES)
    }

    @Test
    fun missingModel_cancelsToFallbackWithoutFiles() = runBlocking {
        val runner = OnnxRawDenoiserRunner(resolveModelPath = { null })
        val frame = com.nous.camera.engine.raw.LinearRgbFrame(
            width = 32,
            height = 32,
            pixels = FloatArray(32 * 32 * 3) { 0.25f },
        )

        val result = runner.denoise(frame)

        assertThat(result).isNull()
        runner.close()
    }
}
