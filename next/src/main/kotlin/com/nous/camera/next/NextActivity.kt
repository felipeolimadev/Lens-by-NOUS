package com.nous.camera.next

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import com.felipeserver.nous.designsystem.components.NousButton
import com.felipeserver.nous.designsystem.foundation.NousSpacing
import com.felipeserver.nous.designsystem.foundation.NousTheme
import com.nous.camera.next.capture.CameraInventory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class NextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NousTheme { InventoryRoute() } }
    }
}

internal enum class InventoryStatus { IDLE, READING, READY, DENIED, FAILED, SAVED }

@Composable
private fun InventoryRoute() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf(InventoryStatus.IDLE) }
    var busy by remember { mutableStateOf(false) }

    fun readInventory() {
        if (busy) return
        busy = true
        status = InventoryStatus.READING
        report = null
        scope.launch {
            try {
                report = withContext(Dispatchers.IO) { CameraInventory.read(context.applicationContext) }
                status = InventoryStatus.READY
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { status = InventoryStatus.FAILED }
            finally { busy = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) readInventory() else status = InventoryStatus.DENIED
    }
    val capturePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) context.startActivity(Intent(context,CaptureLabActivity::class.java))
        else status = InventoryStatus.DENIED
    }
    val guidedPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) context.startActivity(Intent(context,CaptureLabActivity::class.java).putExtra("guided_validation",true))
        else status = InventoryStatus.DENIED
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val data = report
        if (uri != null && data != null && !busy) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "w")?.use { it.write(data.toByteArray(Charsets.UTF_8)) }
                            ?: error("No output stream")
                    }
                    status = InventoryStatus.SAVED
                } catch (c: CancellationException) { throw c }
                catch (_: Exception) { status = InventoryStatus.FAILED }
                finally { busy = false }
            }
        }
    }
    FoundationScreen(
        status = status,
        busy = busy,
        report = report,
        onRead = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                readInventory()
            else permission.launch(Manifest.permission.CAMERA)
        },
        onExport = { export.launch("LensNext_CameraInventory.json") },
        onGuided = {
            if (ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                context.startActivity(Intent(context,CaptureLabActivity::class.java).putExtra("guided_validation",true))
            else guidedPermission.launch(Manifest.permission.CAMERA)
        },
        onCapture = {
            if (ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                context.startActivity(Intent(context,CaptureLabActivity::class.java))
            else capturePermission.launch(Manifest.permission.CAMERA)
        },
    )
}

@Composable
internal fun FoundationScreen(
    status: InventoryStatus = InventoryStatus.IDLE,
    busy: Boolean = false,
    report: String? = null,
    onRead: () -> Unit = {},
    onExport: () -> Unit = {},
    onCapture: () -> Unit = {},
    onGuided: () -> Unit = {},
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(NousSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(NousSpacing.md),
        ) {
            Text(stringResource(R.string.lab_status), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.lab_title), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.lab_subtitle), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.lab_description), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.lab_offline), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            NousButton(onClick = onRead, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.inventory_read))
            }
            NousButton(onClick = onCapture, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.capture_open))
            }
            NousButton(onClick = onGuided, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.guided_open))
            }
            val message = when (status) {
                InventoryStatus.IDLE -> R.string.inventory_idle
                InventoryStatus.READING -> R.string.inventory_reading
                InventoryStatus.READY -> R.string.inventory_ready
                InventoryStatus.DENIED -> R.string.inventory_denied
                InventoryStatus.FAILED -> R.string.inventory_failed
                InventoryStatus.SAVED -> R.string.inventory_saved
            }
            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
            if (report != null) {
                NousButton(onClick = onExport, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.inventory_export))
                }
                val count = remember(report) { JSONObject(report).getInt("camera_count") }
                Text(stringResource(R.string.inventory_count,count), style = MaterialTheme.typography.titleMedium)
                Text(report, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Preview(name = "Foundation light", showBackground = true)
@Composable private fun LightPreview() = NousTheme(darkTheme = false) { FoundationScreen() }

@Preview(name = "Foundation dark", showBackground = true)
@Composable private fun DarkPreview() = NousTheme(darkTheme = true) { FoundationScreen() }

@Preview(name = "Permission denied", showBackground = true)
@Composable private fun DeniedPreview() = NousTheme { FoundationScreen(status = InventoryStatus.DENIED) }
