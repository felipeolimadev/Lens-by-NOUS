package com.nous.camera.feature.tests

import android.os.Build
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nous.camera.NousApplication
import com.nous.camera.core.model.NeuralModelId
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the production importer and orchestrator, never a reimplementation of them. */
@RunWith(AndroidJUnit4::class)
class HostedPhotoBenchmarkTest {
    private val expected = mapOf(
        TestScenario.DAYLIGHT to "e0c86a502efea645bd61d6ab96cc94efedb30fe0002e52501a1eba36fcc44e32",
        TestScenario.BACKLIT to "d2f57101a50d35072a62a3ded9253b1fb7231a5d8a98c06e855aee1c850ad6b9",
        TestScenario.NIGHT to "20154db40292e0f66a4061457bca70a22cbc8aaccc1b8f167d4500d740e90ad3",
        TestScenario.LOW_KEY to "25e9b4a5d237bab5fc02144259f2126a7fe389995c93c247ec697be0dc538bf0",
        TestScenario.INDOOR to "eaf04b58205e132cb39b3b4e4843773a5a68448f786f145e1055fa8b3aecae90",
        TestScenario.MOTION to "69e484b090e80c7632a02c1081deaff2de6d7e885a7a729fdb70b84a85286a04",
        TestScenario.PORTRAIT to "466c82fc872ed9dd78e193766f1da8a04b6a9d236c9037dacc2b6694c20ebd10",
        TestScenario.LANDSCAPE to "c35009686a01524de323405f15d51ec57cba82d4d72932a4a7391a568ecb21f2",
        TestScenario.FRONT to "a67c013bd3b414f5c153e42a559f75a36e35dd30e173f764c86890b9994af7b6",
    )

    @Test fun runPinnedCorpus() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nousHostedPhotoBenchmark") == "true")
        check(Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
            Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")) {
            "This benchmark is restricted to disposable emulators."
        }
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NousApplication
        val container = app.container
        val store = container.photoTestSession
        check(store.snapshot().slots.none { it.completed || it.pending }) { "Expected a fresh emulator; will not overwrite an existing session." }
        val output = File(app.filesDir, "hosted-photo-benchmark").apply { mkdirs() }
        val failures = mutableListOf<String>()
        val models = container.modelDownloadRepository
        for (id in listOf(NeuralModelId.ZERO_DCE_FP16, NeuralModelId.U2NET_MATTING_FP16,
            NeuralModelId.HVI_CIDNET_GENERALIZATION, NeuralModelId.ADAPTIVE_PHOTO_NET_INT8)) {
            models.downloadModel(id)
            check(!models.resolveInstalledModelPath(id).isNullOrBlank()) { "Required model unavailable: $id" }
        }
        for (scenario in TestScenario.entries) {
            try {
                val attempt = store.importBenchmark(scenario)
                val original = File(checkNotNull(Uri.parse(store.source(scenario, attempt)).path))
                val sha = sha256(original)
                check(sha == expected.getValue(scenario)) {
                    "Corpus changed: ${scenario.id}, expected ${expected.getValue(scenario)}, received $sha"
                }
                container.runWebPhotoBenchmark(scenario)
                File(output, "progress.txt").appendText("${scenario.id}: completed $sha\n")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = "${scenario.id}: ${e.javaClass.simpleName}: ${e.message}"
                failures += failure
                File(output, "progress.txt").appendText("$failure\n")
            }
        }
        check(failures.isEmpty()) { failures.joinToString("\n") }
        check(store.snapshot().allCompleted)
        store.saveDiagnostics(container.collectPhotoTestDiagnostics())
        val zip = File(output, "Lens_Test_Session.zip")
        zip.outputStream().use { store.exportZip(it) }
        check(zip.length() > 0)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
