package com.nous.camera.engine.generative

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class DistractionSignalTest {
    @Test
    fun proposesOneSmallHighContrastPeripheralObjectOnKnownBackground() {
        val scene = syntheticScene()

        val candidate = DistractionSignal.detect(scene, knownBackground(), BooleanArray(scene.size))

        assertThat(candidate).isNotNull()
        assertThat(candidate!!.confidence).isAtLeast(.78f)
        assertThat(candidate.left).isAtLeast(45)
        assertThat(candidate.mask.count { it == 0.toByte() }).isAtMost(13 * 13)
        assertThat(candidate.mask.count { it == 0.toByte() }).isAtLeast(10)
        assertThat(candidate.mask[27 * 64 + 47]).isEqualTo(0xff.toByte())
    }

    @Test
    fun rejectsCentralObjects() {
        val scene = syntheticScene(centerX = 32, centerY = 32)

        assertThat(DistractionSignal.detect(scene, knownBackground(), BooleanArray(scene.size))).isNull()
    }

    @Test
    fun rejectsObjectCoveredByProtectedTextMask() {
        val scene = syntheticScene()
        val protected = BooleanArray(scene.size)
        for (y in 22..34) for (x in 48..60) protected[y * 64 + x] = true

        assertThat(DistractionSignal.detect(scene, knownBackground(), protected)).isNull()
    }

    @Test
    fun rejectsObjectInsideProtectedSubjectMask() {
        val scene = syntheticScene()
        val subject = BooleanArray(scene.size)
        for (y in 22..34) for (x in 48..60) subject[y * 64 + x] = true

        assertThat(DistractionSignal.detect(scene, knownBackground(), subject)).isNull()
    }

    @Test
    fun rejectsCandidateWhenProtectedContentTouchesItsSafetyMargin() {
        val scene = syntheticScene()
        val protected = BooleanArray(scene.size)
        protected[27 * 64 + 47] = true

        assertThat(DistractionSignal.detect(scene, knownBackground(), protected)).isNull()
    }

    @Test
    fun rejectsAStringOfTextLikeHighContrastMarksAsAmbiguous() {
        val scene = IntArray(64 * 64) { 0xff808080.toInt() }
        for (x in 49..51) for (y in 20..30) scene[y * 64 + x] = 0xfff01010.toInt()
        for (x in 55..57) for (y in 20..30) scene[y * 64 + x] = 0xfff01010.toInt()
        for (x in 61..63) for (y in 20..30) scene[y * 64 + x] = 0xfff01010.toInt()

        assertThat(DistractionSignal.detect(scene, knownBackground(), BooleanArray(scene.size))).isNull()
    }

    @Test
    fun rejectsMultiplePlausibleObjectsAsAmbiguous() {
        val scene = syntheticScene()
        addObject(scene, centerX = 13, centerY = 12)

        assertThat(DistractionSignal.detect(scene, knownBackground(), BooleanArray(scene.size))).isNull()
    }

    @Test
    fun rejectsUnknownBackgroundMaskShape() {
        assertThat(DistractionSignal.detect(IntArray(4), FloatArray(4), BooleanArray(4))).isNull()
    }

    @Test
    fun compositionPreservesEveryUnmaskedPixelExactly() {
        val original = intArrayOf(0x7f123456, 0xff102030.toInt(), 0xff405060.toInt(), 0xff708090.toInt())
        val fill = booleanArrayOf(false, true, false, false)
        val generated = ByteArray(512 * 512 * 3) { 0x22 }

        val result = ExactMaskCompositor.compose(original, generated, fill, width = 2, height = 2)

        assertThat(result[0]).isEqualTo(original[0])
        assertThat(result[2]).isEqualTo(original[2])
        assertThat(result[3]).isEqualTo(original[3])
        assertThat(result[1]).isNotEqualTo(original[1])
    }

    @Test
    fun miganTensorUsesAndRestoresNchwChannelOrder() {
        val hwc = byteArrayOf(1, 11, 21, 2, 12, 22, 3, 13, 23, 4, 14, 24)

        val chw = MiganTensorLayout.toChw(hwc, side = 2)

        assertThat(chw).isEqualTo(byteArrayOf(1, 2, 3, 4, 11, 12, 13, 14, 21, 22, 23, 24))
        assertThat(MiganTensorLayout.toHwc(chw, side = 2)).isEqualTo(hwc)
    }

    private fun syntheticScene(): IntArray = syntheticScene(centerX = 54, centerY = 27)

    private fun syntheticScene(centerX: Int, centerY: Int): IntArray = IntArray(64 * 64) { 0xff808080.toInt() }
        .also { addObject(it, centerX, centerY) }

    private fun addObject(scene: IntArray, centerX: Int, centerY: Int) {
        for (y in centerY - 5..centerY + 5) for (x in centerX - 5..centerX + 5) {
            scene[y * 64 + x] = 0xfff01010.toInt()
        }
    }

    private fun knownBackground(): FloatArray = FloatArray(64 * 64) { 1f }
}
