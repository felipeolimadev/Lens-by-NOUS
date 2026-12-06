package com.nous.camera.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class DepthMapTest {
    @Test
    fun resizedTo_matchesTargetDimensionsAndPayload() {
        val source = DepthMap(
            width = 2,
            height = 2,
            normalizedDepth = floatArrayOf(0f, 0.25f, 0.75f, 1f),
            subjectDepthMedian = 0.2f,
            backgroundDepthMedian = 0.8f,
            depthSeparationScore = 0.6f,
        )

        val resized = source.resizedTo(4, 3)

        assertThat(resized.width).isEqualTo(4)
        assertThat(resized.height).isEqualTo(3)
        assertThat(resized.normalizedDepth).hasLength(12)
        assertThat(resized.normalizedDepth.all { it in 0f..1f }).isTrue()
    }
}
