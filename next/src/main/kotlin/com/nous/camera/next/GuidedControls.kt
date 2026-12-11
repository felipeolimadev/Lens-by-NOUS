package com.nous.camera.next

import android.content.ClipData
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.felipeserver.nous.designsystem.components.NousButton
import com.felipeserver.nous.designsystem.components.NousButtonStyle
import com.felipeserver.nous.designsystem.foundation.NousSpacing
import com.nous.camera.next.capture.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GuidedControls(run: GuidedRun, camera: JpegCamera, ui: CameraUi, resumed: Boolean,
    rotation: () -> Int, retry: () -> Unit, back: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val orientation = if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE)
        "landscape" else "portrait"
    var progress by remember { mutableStateOf<GuidedRun.Progress?>(null) }
    val revision by run.changes.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var autoStress by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(ui.phase,ui.saved,ui.message,revision,resumed) {
        try { progress = withContext(Dispatchers.IO) { run.progress() } }
        catch (c: CancellationException) { throw c }
        catch (_:Exception) { message = "Não foi possível ler o progresso. Tente reabrir o laboratório." }
    }
    LaunchedEffect(ui.message,resumed) {
        if (!resumed || (ui.message != null && ui.message != "jpeg_saved")) autoStress = false
    }
    val p=progress
    val step=p?.next
    val ready=resumed && ui.phase == Phase.PREVIEW && !busy && p != null
    val orientationOk=step?.orientation == null || step.orientation == orientation
    LaunchedEffect(autoStress,ready,step?.id,orientation) {
        if (autoStress && ready && step?.stress == true) {
            delay(800)
            camera.shutter(rotation(),step.id,orientation)
        } else if (autoStress && step == null && p != null) autoStress = false
    }

    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(NousSpacing.sm)) {
        Text("Use somente cenas sem pessoas, documentos ou dados privados. O ZIP inclui as fotos originais; nada é enviado automaticamente.",
            style = MaterialTheme.typography.bodySmall)
        Text(if (p == null) "Carregando sessão salva…" else "JPEG: ${p.scenes}/20 cenas · ${p.saved}/100 capturas · ${p.attempts} tentativas",
            style = MaterialTheme.typography.titleMedium)
        Text("Estado: "+ui.phase.name,style=MaterialTheme.typography.labelMedium)
        ui.message?.let { Text(if(it=="jpeg_saved") "Foto de teste salva na pasta privada." else "Diagnóstico: "+it,
            style=MaterialTheme.typography.bodySmall) }
        if (step != null) {
            Text(if(step.stress) "Stress opcional até 100 capturas" else "Foto "+((p?.scenes ?: 0)+1)+" de 20",style=MaterialTheme.typography.titleMedium)
            Text(step.scene,style=MaterialTheme.typography.bodyMedium)
            step.orientation?.let {
                Text(if(it=="portrait") "Segure na vertical." else "Gire para horizontal; habilite a rotação automática se necessário.",
                    color=if(orientationOk) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    style=MaterialTheme.typography.bodyMedium)
            }
            NousButton(onClick={camera.shutter(rotation(),step.id,orientation)},enabled=ready && orientationOk && !autoStress,
                modifier=Modifier.fillMaxWidth()) { Text("Tirar foto do teste") }
            if(step.stress) {
                NousButton(onClick={autoStress=!autoStress}, enabled=autoStress || ready, style=NousButtonStyle.Secondary,
                    modifier=Modifier.fillMaxWidth()) { Text(if(autoStress) "Parar stress automático" else "Executar stress automático até 100") }
                Text("Mantenha o aparelho apoiado e acompanhe. Pare se aquecer. O stress para em falha, pausa, limite térmico ou armazenamento.",
                    style=MaterialTheme.typography.bodySmall)
            }
        } else if(p != null) Text("100 capturas registradas. Conclua as verificações abaixo.")
        if(ui.phase == Phase.CLOSED) {
            NousButton(onClick=retry,style=NousButtonStyle.Secondary,modifier=Modifier.fillMaxWidth()) { Text("Reabrir câmera") }
        }
        if ((p?.scenes ?: 0) >= 20) {
            NousButton(onClick={camera.shutter(rotation(),"interrupt_extra",orientation)},enabled=ready && !autoStress,
                style=NousButtonStyle.Secondary,modifier=Modifier.fillMaxWidth()) { Text("Captura extra para testar interrupção") }
        }
        if (p != null) LabGallery(p.photos, showRecent = true)
        Text("Verificações manuais · "+(p?.checks?.size ?: 0)+"/"+GuidedProtocol.checks.size,
            style=MaterialTheme.typography.titleMedium)
        Text("Execute cada instrução e informe o resultado real. Pode pular se não for possível.",style=MaterialTheme.typography.bodySmall)
        GuidedProtocol.checks.forEach { check ->
            Text(check.instruction,style=MaterialTheme.typography.bodyMedium)
            val selected=p?.checks?.get(check.id)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(NousSpacing.xs)) {
                listOf("pass" to "OK","fail" to "Falhou","skipped" to "Pular").forEach { (value,label) ->
                    NousButton(onClick={
                        scope.launch {
                            busy=true
                            try { withContext(Dispatchers.IO) { run.mark(check.id,value) } }
                            catch(c:CancellationException){throw c}
                            catch(_:Exception){message="Falha ao registrar verificação."}
                            finally{busy=false}
                        }
                    },enabled=!busy && !autoStress && ui.phase != Phase.CAPTURING,
                        style=if(selected==value) NousButtonStyle.Primary else NousButtonStyle.Secondary,
                        modifier=Modifier.weight(1f)) { Text(label) }
                }
            }
            if(selected!=null) Text("Registrado: "+when(selected){"pass"->"OK";"fail"->"Falhou";else->"Pulado"},
                style=MaterialTheme.typography.labelMedium)
        }
        Text("RAW/DNG, negociação RAW/YUV, GPU e fallback ainda não implementados: serão sinalizados como pendentes no relatório.",
            style=MaterialTheme.typography.bodySmall)
        Text("Fotos privadas do teste: "+((p?.bytes ?: 0)/1048576)+" MiB de até 512 MiB por versão.",
            style=MaterialTheme.typography.bodySmall)
        message?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
        NousButton(onClick={
            autoStress=false
            busy=true
            scope.launch {
                try {
                    val file=withContext(Dispatchers.IO) { run.export() }
                    val uri=FileProvider.getUriForFile(context,context.packageName+".guidedfiles",file)
                    val send=Intent(Intent.ACTION_SEND).apply {
                        type="application/zip"
                        putExtra(Intent.EXTRA_STREAM,uri)
                        clipData=ClipData.newUri(context.contentResolver,file.name,uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send,"Compartilhar ZIP de validação"))
                    message="ZIP gerado. Escolha o destino para compartilhar."
                } catch(c:CancellationException){throw c}
                catch(_:Exception){message="Não foi possível gerar/compartilhar o ZIP. Confira espaço livre e tente novamente."}
                finally{busy=false}
            }
        },enabled=!busy && !autoStress && ui.phase != Phase.CAPTURING,modifier=Modifier.fillMaxWidth()) {
            Text(if(busy) "Aguarde…" else "Compartilhar ZIP (inclui fotos)")
        }
        NousButton(onClick=back,enabled=!busy,style=NousButtonStyle.Secondary,modifier=Modifier.fillMaxWidth()) { Text("Voltar; progresso salvo") }
    }
}
