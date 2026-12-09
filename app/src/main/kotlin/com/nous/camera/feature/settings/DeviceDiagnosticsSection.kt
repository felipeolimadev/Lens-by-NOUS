package com.nous.camera.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nous.camera.core.designsystem.spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun DeviceDiagnosticsSection(viewModel: SettingsViewModel) {
    val state by viewModel.diagnostics.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val spacing = MaterialTheme.spacing
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var pendingExport by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val report = viewModel.diagnostics.value.report
        pendingExport = false
        if (uri != null && report != null) {
            exporting = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                            output.write(report.toByteArray(Charsets.UTF_8))
                        } ?: throw IOException("Output unavailable")
                    }
                    exportMessage = "Relatório JSON salvo."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    exportMessage = "Não foi possível salvar o relatório."
                } finally {
                    exporting = false
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(spacing.s4),
        verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
        Text("Descubra as capacidades reais da câmera, do sensor, da GPU e dos modelos instalados.",
            style = MaterialTheme.typography.bodyMedium)
        Text("O relatório inclui até 12 revelações recentes: exposição, orientação, tempos, qualidade e operações. Nenhuma imagem, URI, localização ou identificador único é coletado. Os dados ficam no aparelho até você exportar.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { exportMessage = null; viewModel.runDiagnostics(true) },
            enabled = !state.running && !exporting && !pendingExport,
            modifier = Modifier.fillMaxWidth()) {
            Text("Executar diagnóstico completo")
        }
        OutlinedButton(onClick = { exportMessage = null; viewModel.runDiagnostics(false) },
            enabled = !state.running && !exporting && !pendingExport,
            modifier = Modifier.fillMaxWidth()) {
            Text("Somente inventário do dispositivo")
        }
        Text("O teste completo executa inferências locais com padrões sintéticos. Pode aquecer o aparelho. Não captura fotos, não instala modelos e não mede a qualidade fotográfica real.",
            style = MaterialTheme.typography.bodySmall)
        if (state.running) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text("Coletando capacidades e executando testes locais…")
            TextButton(onClick = viewModel::cancelDiagnostics) { Text("Cancelar") }
        }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val report = state.report
        if (report != null) {
            Text("Relatório pronto · ${report.toByteArray(Charsets.UTF_8).size / 1024} KB",
                style = MaterialTheme.typography.titleSmall)
            Button(onClick = {
                pendingExport = true
                try { saveLauncher.launch("Lens_Device_Diagnostics.json") }
                catch (_: Exception) { pendingExport = false; exportMessage = "Seletor de arquivos indisponível." }
            }, enabled = !state.running && !exporting && !pendingExport,
                modifier = Modifier.fillMaxWidth()) { Text("Salvar relatório JSON") }
            OutlinedButton(onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Lens diagnostics", report))
                exportMessage = "Relatório copiado."
            }, modifier = Modifier.fillMaxWidth()) { Text("Copiar relatório") }
        }
        exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        TextButton(onClick = { confirmClear = true }, enabled = !state.running && !exporting && !pendingExport) {
            Text("Limpar histórico de diagnóstico")
        }
    }
    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false },
            title = { Text("Limpar histórico?") },
            text = { Text("Remove somente os registros técnicos locais. Suas fotos, modelos e preferências serão preservados.") },
            confirmButton = { TextButton(onClick = {
                confirmClear = false
                exportMessage = null
                viewModel.clearDiagnostics()
            }) { Text("Limpar") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } })
    }
}
