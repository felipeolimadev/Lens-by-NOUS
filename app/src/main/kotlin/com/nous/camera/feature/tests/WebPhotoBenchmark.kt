package com.nous.camera.feature.tests

import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Small, curated, openly licensed corpus. No user images are uploaded. */
internal object WebPhotoBenchmark {
    private data class Sample(val file: String, val author: String, val license: String, val width: Int? = null)
    private val samples = mapOf(
        TestScenario.DAYLIGHT to Sample("Lake Zurich Fresh Bright Day Landscape.jpg", "Aabdul1", "by-sa/4.0"),
        TestScenario.BACKLIT to Sample("Backlighting portrait.jpg", "Guillermo Carlos Gómez", "by-sa/4.0", 1920),
        TestScenario.NIGHT to Sample("Dark room with street light shining through window (night mode off).jpg", "Almanta", "by-sa/4.0"),
        TestScenario.LOW_KEY to Sample("Street Light in a Night.jpg", "Maje203", "by-sa/4.0"),
        TestScenario.INDOOR to Sample("\"BCE Place, Mixed Lighting\" (3985002169).jpg", "Randolph Croft", "by/2.0"),
        TestScenario.MOTION to Sample("Central Park Biking Motion Blur - Flickr - holl7510.jpg", "Brian Holland", "by/2.0", 1920),
        TestScenario.PORTRAIT to Sample("Street sign.jpg", "Zacharie Grossen", "by-sa/3.0"),
        TestScenario.LANDSCAPE to Sample("Landscape with mountain, forest and lake with reflection.jpg", "Dev Vora", "by/4.0", 3840),
        TestScenario.FRONT to Sample("Post-OCR Self-Portrait.jpg", "Formalis", "by-sa/4.0"),
    )
    private const val MAX_BYTES = 20L * 1024 * 1024
    private const val MAX_PIXELS = 16_000_000L

    suspend fun download(scenario: TestScenario, destination: File): JSONObject {
        val sample = samples.getValue(scenario)
        val filename = Uri.encode(sample.file.replace(' ', '_'))
        val page = "https://commons.wikimedia.org/wiki/File:$filename"
        val initial = "https://commons.wikimedia.org/wiki/Special:FilePath/$filename" +
            (sample.width?.let { "?width=$it" } ?: "")
        var url = URL(initial)
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        var finished = false
        repeat(5) {
            if (!finished) {
                currentCoroutineContext().ensureActive()
                check(url.protocol == "https" && url.host in setOf("commons.wikimedia.org", "upload.wikimedia.org", "thumb.wikimedia.org")) {
                    "Redirecionamento não autorizado."
                }
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 25_000
                    connection.setRequestProperty("User-Agent", "Lens-by-NOUS/1.0 (https://github.com/felipeolimadev/Lens-by-NOUS)")
                    when (connection.responseCode) {
                        301, 302, 303, 307, 308 -> {
                            url = URL(url, connection.getHeaderField("Location") ?: error("Redirecionamento sem destino"))
                        }
                        200 -> {
                            check(connection.contentType?.substringBefore(';') == "image/jpeg") { "A resposta não é JPEG." }
                            check(connection.contentLengthLong <= MAX_BYTES) { "Amostra excede o limite." }
                            connection.inputStream.use { input ->
                                destination.outputStream().use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        copied += n
                                        check(copied <= MAX_BYTES) { "Amostra excede o limite." }
                                        digest.update(buffer, 0, n)
                                        output.write(buffer, 0, n)
                                    }
                                }
                            }
                            finished = true
                        }
                        else -> error("Wikimedia HTTP ${connection.responseCode}")
                    }
                } finally {
                    connection.disconnect()
                }
            }
        }
        check(finished && copied > 0) { "Download incompleto." }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(destination.absolutePath, bounds)
        check(bounds.outMimeType == "image/jpeg" && bounds.outWidth > 0 && bounds.outHeight > 0 &&
            bounds.outWidth.toLong() * bounds.outHeight <= MAX_PIXELS) { "JPEG inválido ou resolução fora do orçamento." }
        val license = "https://creativecommons.org/licenses/${sample.license}/"
        return JSONObject()
            .put("kind", "curated_web_photo")
            .put("catalog", "wikimedia-commons-v1")
            .put("title", sample.file)
            .put("author", sample.author)
            .put("source_page", page)
            .put("download_url", url.toString())
            .put("license_url", license)
            .put("derivative_license_url", license)
            .put("changes", "Lens automatic enhancement; original file as downloaded")
            .put("requested_width", sample.width ?: JSONObject.NULL)
            .put("sha256", digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
            .put("bytes", copied)
            .put("width", bounds.outWidth)
            .put("height", bounds.outHeight)
            .put("device_camera_capture_tested", false)
    }
}
