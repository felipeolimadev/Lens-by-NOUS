package com.nous.camera.engine

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.engine.generative.RemovalCandidate
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LocalRemovalScoringTest {
    @Test
    fun balancedFrameCanPassLocalRemovalWhenDistinctObjectIsReplacedByBackground() {
        val source = IntArray(SIDE * SIDE) { gray(128) }
        val output = source.copyOf()
        val mask = ByteArray(SIDE * SIDE) { 0xff.toByte() }
        for (y in 28..35) for (x in 28..35) {
            val index = y * SIDE + x
            source[index] = 0xffff2222.toInt()
            output[index] = gray(128)
            mask[index] = 0
        }

        val gain = LocalRemovalScoring.improvement(source, output, SIDE, SIDE, proposal(mask))

        assertThat(gain).isAtLeast(LocalRemovalScoring.MIN_RELATIVE_IMPROVEMENT)
    }

    @Test
    fun visibleFillSeamAndAnyChangeOutsideMaskAreRejected() {
        val source = IntArray(SIDE * SIDE) { gray(128) }
        val seam = source.copyOf()
        val changedFace = source.copyOf()
        val mask = ByteArray(SIDE * SIDE) { 0xff.toByte() }
        for (y in 28..35) for (x in 28..35) {
            val index = y * SIDE + x
            source[index] = 0xffff2222.toInt()
            seam[index] = 0xff000000.toInt()
            mask[index] = 0
        }
        changedFace[0] = 0xffeeeeee.toInt()

        assertThat(LocalRemovalScoring.improvement(source, seam, SIDE, SIDE, proposal(mask))).isNull()
        assertThat(LocalRemovalScoring.improvement(source, changedFace, SIDE, SIDE, proposal(mask))).isNull()
    }

    private fun proposal(mask: ByteArray) = RemovalCandidate(
        boundsNormalized = NormalizedRect(28f / SIDE, 28f / SIDE, 36f / SIDE, 36f / SIDE),
        confidence = 0.9f,
        maskWidth = SIDE,
        maskHeight = SIDE,
        mask = mask,
        sourceWidth = SIDE,
        sourceHeight = SIDE,
    )

    private fun gray(value: Int) = (0xff shl 24) or (value shl 16) or (value shl 8) or value

    companion object { private const val SIDE = 64 }
}
