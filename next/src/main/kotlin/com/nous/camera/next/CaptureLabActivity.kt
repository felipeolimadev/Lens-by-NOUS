package com.nous.camera.next

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.felipeserver.nous.designsystem.components.NousButton
import com.felipeserver.nous.designsystem.components.NousButtonStyle
import com.felipeserver.nous.designsystem.foundation.NousSpacing
import com.felipeserver.nous.designsystem.foundation.NousTheme
import com.nous.camera.next.capture.CameraUi
import com.nous.camera.next.capture.JpegCamera
import com.nous.camera.next.capture.GuidedRun
import com.nous.camera.next.capture.JpegStore
import com.nous.camera.next.capture.LabPhoto
import com.nous.camera.next.capture.Phase
import com.nous.camera.next.capture.PreviewInfo
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Diagnostic camera screen. UI owns lifecycle and preview geometry; camera actor owns HAL. */
class CaptureLabActivity : ComponentActivity() {
    private var ui by mutableStateOf(CameraUi())
    private var view: TextureView? = null
    private var resumed by mutableStateOf(false)
    private var guided: GuidedRun? = null
    private var previewSampleStart = 0L
    private var previewUpdates = 0
    private fun resetPreviewSample() { previewSampleStart=0L; previewUpdates=0 }
    private lateinit var camera: JpegCamera

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finish()
            return
        }
        if (intent.getBooleanExtra("guided_validation",false)) {
            guided = try { GuidedRun.open(this) } catch (_: Exception) {
                Toast.makeText(this,R.string.inventory_failed,Toast.LENGTH_LONG).show()
                finish()
                return
            }
        }
        camera = JpegCamera(this,guided) { next ->
            if (!isDestroyed) {
                if (next.phase != Phase.PREVIEW || ui.phase != Phase.PREVIEW) resetPreviewSample()
                ui = next
                applyTransform()
            }
        }
        setContent {
            NousTheme {
                var report by remember { mutableStateOf<String?>(null) }
                var exportBusy by remember { mutableStateOf(false) }
                var exportMessage by remember { mutableStateOf<Int?>(null) }
                val scope = rememberCoroutineScope()
                var referencePhotos by remember { mutableStateOf<List<LabPhoto>?>(null) }
                var referenceError by remember { mutableStateOf(false) }
                val referenceRevision by JpegStore.changes.collectAsState()
                LaunchedEffect(resumed,ui.saved,ui.phase,referenceRevision) {
                    if (guided == null && resumed) {
                        try { referencePhotos = withContext(Dispatchers.IO) { JpegStore.photos(applicationContext) }; referenceError=false }
                        catch (c: CancellationException) { throw c }
                        catch (_: Exception) { referenceError=true }
                    }
                }
                val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                    val data = report
                    report = null
                    if (uri == null || data == null) exportBusy = false
                    else scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                contentResolver.openOutputStream(uri,"w")?.use { it.write(data.toByteArray(Charsets.UTF_8)) }
                                    ?: error("No output stream")
                            }
                            exportMessage = R.string.inventory_saved
                        } catch (c: CancellationException) { throw c }
                        catch (_: Exception) { exportMessage = R.string.inventory_failed }
                        finally { exportBusy = false }
                    }
                }
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(NousSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(NousSpacing.md),
                    ) {
                        Text(stringResource(if (guided == null) R.string.capture_title else R.string.guided_title), style = MaterialTheme.typography.titleLarge)
                        if (guided == null) Text(stringResource(R.string.capture_subtitle), style = MaterialTheme.typography.bodyMedium)
                        AndroidView(factory = {
                            TextureView(it).also { textureView ->
                                view = textureView
                                textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                                        if (resumed) start()
                                    }
                                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                                        applyTransform()
                                    }
                                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                        camera.stop()
                                        // View owns the SurfaceTexture; actor closes its Surface wrapper/device.
                                        return true
                                    }
                                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                                        if (guided == null || !resumed || ui.phase != Phase.PREVIEW) { resetPreviewSample(); return }
                                        val now=SystemClock.elapsedRealtime()
                                        if(previewSampleStart==0L) previewSampleStart=now
                                        previewUpdates++
                                        if(now-previewSampleStart>=5000) {
                                            camera.guidedPreviewSample(previewUpdates,now-previewSampleStart)
                                            resetPreviewSample()
                                        }
                                    }
                                }
                            }
                        }, modifier = Modifier.fillMaxWidth().weight(1f))
                        val run = guided
                        if (run != null) {
                            GuidedControls(run,camera,ui,resumed,::rotationDegrees,::start,::finish,Modifier.weight(1.5f))
                        } else {
                        val phaseLabel = when (ui.phase) {
                            Phase.CLOSED -> R.string.capture_closed
                            Phase.OPENING -> R.string.capture_opening
                            Phase.CONFIGURING -> R.string.capture_configuring
                            Phase.PREVIEW -> R.string.capture_preview
                            Phase.CAPTURING -> R.string.capture_capturing
                            Phase.CLOSING -> R.string.capture_closing
                            Phase.FAILED -> R.string.capture_failed
                        }
                        Text(stringResource(phaseLabel), style = MaterialTheme.typography.bodyMedium)
                        ui.message?.let { message ->
                            Text(if (message == "jpeg_saved") stringResource(R.string.capture_saved)
                                else stringResource(R.string.capture_error,message),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Text(if(referenceError) "Não foi possível ler as fotos salvas." else referencePhotos?.let {
                            "Fotografias salvas: ${it.size}"
                        } ?: "Carregando fotos salvas…", style = MaterialTheme.typography.labelMedium)
                        referencePhotos?.let { LabGallery(it, showRecent = false) }
                        NousButton(onClick = { camera.shutter(rotationDegrees()) },
                            enabled = ui.phase == Phase.PREVIEW, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.capture_shutter))
                        }
                        if (ui.phase == Phase.CLOSED) {
                            NousButton(onClick = { start() }, style = NousButtonStyle.Secondary,
                                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.capture_retry)) }
                        }
                        exportMessage?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                        NousButton(onClick = {
                            exportBusy = true
                            camera.report { json ->
                                report = json
                                exporter.launch("LensNext_JpegProbe.json")
                            }
                        }, enabled = !exportBusy && ui.phase != Phase.CAPTURING,
                            style = NousButtonStyle.Secondary, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.inventory_export))
                        }
                        NousButton(onClick = { finish() }, style = NousButtonStyle.Secondary,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.capture_back)) }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::camera.isInitialized) {
            camera.guidedEvent("activity_resume", "rotation="+rotationDegrees())
            start()
        }
    }

    override fun onPause() {
        resumed = false
        resetPreviewSample()
        if (::camera.isInitialized) {
            camera.guidedEvent("activity_pause", "rotation="+rotationDegrees())
            camera.stop()
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::camera.isInitialized) {
            camera.guidedEvent("activity_destroy", "changing_configurations="+isChangingConfigurations)
            camera.dispose()
        }
        super.onDestroy()
    }

    private fun rotationDegrees(): Int = (display?.rotation ?: 0) * 90

    private fun start() {
        if (!resumed || isFinishing || isDestroyed || !::camera.isInitialized) return
        if (ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finish()
            return
        }
        view?.surfaceTexture?.let { camera.start(it,rotationDegrees()) }
    }

    private fun applyTransform() {
        val v = view ?: return
        val p = ui.preview ?: return
        if (v.width <= 0 || v.height <= 0) return
        // TextureView accounts for sensor orientation; undo the non-uniform default
        // scale, fit to view and compensate display rotation. Rear camera only.
        // Reference: Android camera2 preview codelab (Apache-2.0 code samples).
        v.setTransform(fitPreview(v.width,v.height,p,rotationDegrees()))
    }
}

internal fun fitPreview(width: Int, height: Int, info: PreviewInfo, displayDegrees: Int): Matrix {
    val sensorSwapped = info.sensorOrientation % 180 != 0
    val displaySwapped = displayDegrees % 180 != 0
    val naturalWidth = if (sensorSwapped) info.size.height else info.size.width
    val naturalHeight = if (sensorSwapped) info.size.width else info.size.height
    val availableWidth = if (displaySwapped) height else width
    val availableHeight = if (displaySwapped) width else height
    val scale = min(availableWidth.toFloat()/naturalWidth,availableHeight.toFloat()/naturalHeight)
    val cx = width/2f
    val cy = height/2f
    return Matrix().apply {
        setScale(naturalWidth*scale/width,naturalHeight*scale/height,cx,cy)
        postRotate(-displayDegrees.toFloat(),cx,cy)
    }
}
