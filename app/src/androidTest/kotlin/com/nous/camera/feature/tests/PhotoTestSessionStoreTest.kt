package com.nous.camera.feature.tests

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoTestSessionStoreTest {
    @Test fun savedOriginalSurvivesStoreRecreationAndIncompleteExportIsBlocked() = runBlocking {
        // Instrumentation APK's own storage, never the user's target app data.
        val context = InstrumentationRegistry.getInstrumentation().context
        val first = PhotoTestSessionStore(context)
        first.reset()
        try {
            val scenario = TestScenario.DAYLIGHT
            val attempt = first.newAttempt(scenario)
            val (file, _) = first.captureFile(scenario, attempt)
            val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                file.outputStream().use { assertThat(image.compress(Bitmap.CompressFormat.JPEG, 95, it)).isTrue() }
            } finally { image.recycle() }
            assertThat(first.snapshot().slots.first { it.scenario == scenario }.pending).isFalse()
            first.markCaptured(scenario, attempt, "0", 0, "BACK", false)
            val reopened = PhotoTestSessionStore(context)
            val slot = reopened.snapshot().slots.first { it.scenario == scenario }
            assertThat(slot.attempt).isEqualTo(attempt)
            assertThat(slot.pending).isTrue()
            assertThat(slot.completed).isFalse()
            assertThat(reopened.source(scenario, attempt)).isEqualTo(first.source(scenario, attempt))
            assertThat(file.length()).isGreaterThan(0L)
            assertThat(runCatching { reopened.exportZip(ByteArrayOutputStream()) }.isFailure).isTrue()
        } finally { first.reset() }
    }
}
