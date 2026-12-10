package com.nous.camera.engine.quality

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotometricQualityTest {
    private val width = 128
    private val height = 128
    private fun gray(v: Int) = 0xff000000.toInt() or (v.coerceIn(0, 255) * 0x010101)
    private val source = IntArray(width * height) { i ->
        gray(12 + (i % width) / 4 + (i / width) / 8 + if ((i % width) / 13 % 2 == 0) 14 else 0)
    }
    private fun measure(a: IntArray, b: IntArray) = PhotometricQuality.measure(a, b, width, height)

    @Test fun realToneChangeIsNotMistakenForGeometryOrNoiseDamage() {
        val candidate = source.map { SafeTonalCurve.correctPixel(it, 0.65f, true) }.toIntArray()
        val m = measure(source, candidate)
        assertTrue(m.structureOk)
        assertTrue(m.textureOk)
        assertTrue(m.colorOk)
        assertTrue(m.candidateMean > m.sourceMean + 0.10f)
        assertEquals(0f, m.channelClipDelta, 0f)
    }

    @Test fun shiftedAndFlattenedImagesAreNotAccepted() {
        val shifted = IntArray(source.size) { i -> source[(i / width) * width + (i % width + 5) % width] }
        assertFalse(measure(source, shifted).structureOk)
        assertFalse(measure(source, IntArray(source.size) { gray(55) }).structureOk)
    }

    @Test fun blurDoesNotPassJustBecauseLocalToneCanBeFitted() {
        val blurred = IntArray(source.size) { i ->
            val x = i % width
            val y = i / width
            var sum = 0
            for (dy in -5..5) for (dx in -5..5) {
                sum += source[(y + dy).coerceIn(0, height - 1) * width +
                    (x + dx).coerceIn(0, width - 1)] and 255
            }
            gray(sum / 121)
        }
        assertFalse(measure(source, blurred).structureOk)
    }

    @Test fun amplifiedNoiseInFlatAreasIsRejectedEvenWhenStructureIsUnobservable() {
        val flat = IntArray(source.size) { gray(30) }
        val noisy = IntArray(source.size) { i -> gray(if ((i % width + i / width) % 2 == 0) 15 else 65) }
        assertFalse(measure(flat, noisy).textureOk)
    }

    @Test fun monochromeColorCastAndChromaticityDriftAreRejected() {
        assertFalse(measure(source, source.map { it or 0x200000 }.toIntArray()).colorOk)
        val warm = IntArray(source.size) { 0xffb86440.toInt() }
        val green = IntArray(source.size) { 0xff64b840.toInt() }
        assertFalse(measure(warm, green).colorOk)
    }

    @Test fun fallbackPreservesBlackNeutralityAndMonotonicityWithoutNewChannelClipping() {
        assertEquals(gray(0), SafeTonalCurve.correctPixel(gray(0), 1f, true))
        var previous = 0
        for (v in 0..255) {
            val px = SafeTonalCurve.correctPixel(gray(v), 1f, true)
            val channel = px and 255
            assertTrue(channel >= previous)
            assertEquals(channel, px ushr 8 and 255)
            assertEquals(channel, px ushr 16 and 255)
            if (v < 249) assertTrue(channel < 250)
            previous = channel
        }
        val saturated = 0xfff030c0.toInt()
        assertTrue((SafeTonalCurve.correctPixel(saturated, 1f, true) ushr 16 and 255) < 250)
        assertTrue((SafeTonalCurve.correctPixel(gray(220), 0.65f, false) and 255) < 220)
    }

    @Test fun noOpRemainsValid() {
        val m = measure(source, source)
        assertTrue(m.structureOk && m.textureOk && m.colorOk)
        assertEquals(m.sourceMean, m.candidateMean, 0f)
    }
}
