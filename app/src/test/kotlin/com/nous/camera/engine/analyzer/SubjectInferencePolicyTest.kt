package com.nous.camera.engine.analyzer

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class SubjectInferencePolicyTest {
    @Test fun knownFacesUseGeometricMask() {
        assertThat(SubjectInferencePolicy.shouldRunNeural(1, 0.15f, 0.85f, 0.42f)).isFalse()
    }
    @Test fun backlitWithoutFaceMayNeedNeuralMask() {
        assertThat(SubjectInferencePolicy.shouldRunNeural(0, 0.15f, 0.85f, 0.42f)).isTrue()
    }
    @Test fun darkAndUniformScenesSkipHeavySegmentation() {
        assertThat(SubjectInferencePolicy.shouldRunNeural(0, 0.03f, 0.45f, 0.18f)).isFalse()
        assertThat(SubjectInferencePolicy.shouldRunNeural(0, 0.38f, 0.85f, 0.58f)).isFalse()
    }
}
