package com.nous.camera.core.autocapture

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AutoCaptureJobIdTest {
    @Test
    fun sameSourceUriGetsSameDurableJobIdAcrossRestarts() {
        val first = autoCaptureJobId("content://media/photos/123")
        val afterRestart = autoCaptureJobId("content://media/photos/123")

        assertThat(afterRestart).isEqualTo(first)
    }

    @Test
    fun differentSourceUrisGetDifferentJobIds() {
        assertThat(autoCaptureJobId("content://media/photos/123"))
            .isNotEqualTo(autoCaptureJobId("content://media/photos/124"))
    }
}
