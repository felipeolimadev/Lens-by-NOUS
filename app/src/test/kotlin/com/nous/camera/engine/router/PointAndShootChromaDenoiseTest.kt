package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class PointAndShootChromaDenoiseTest {
    @Test fun constantColorAndZeroStrengthAreIdentity() {
        val original = IntArray(25) { 0xff806040.toInt() }
        val filtered = original.copyOf()
        PointAndShootChromaDenoise.apply(filtered, 5, 5, 1f)
        assertThat(filtered.asList()).containsExactlyElementsIn(original.asList()).inOrder()
        filtered[12] = 0xff906030.toInt()
        val before = filtered.copyOf()
        PointAndShootChromaDenoise.apply(filtered, 5, 5, 0f)
        assertThat(filtered.asList()).containsExactlyElementsIn(before.asList()).inOrder()
    }

    @Test fun chromaOutlierIsReducedWithoutChangingGeometryOrAlpha() {
        val pixels = IntArray(25) { 0xff505050.toInt() }
        pixels[12] = 0xff795044.toInt()
        val before = pixels[12]
        PointAndShootChromaDenoise.apply(pixels, 5, 5, 0.8f)
        assertThat((pixels[12] ushr 16) and 255).isLessThan((before ushr 16) and 255)
        assertThat(pixels[12] ushr 24).isEqualTo(255)
        assertThat(pixels.size).isEqualTo(25)
    }

    @Test fun brightDarkEdgeIsPreserved() {
        val original = IntArray(25) { if (it % 5 < 2) 0xff202020.toInt() else 0xffe0e0e0.toInt() }
        val filtered = original.copyOf()
        PointAndShootChromaDenoise.apply(filtered, 5, 5, 1f)
        assertThat(filtered.asList()).containsExactlyElementsIn(original.asList()).inOrder()
    }
}
