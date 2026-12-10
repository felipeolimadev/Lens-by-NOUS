package com.nous.camera.feature.tests

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoTestSessionScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onCapture: (TestScenario, String) -> Unit,
    onResumeCapture: (TestScenario, String) -> Unit,
) {
    val store = container.photoTestSession
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val spacing = MaterialTheme.spacing
    var snapshot by remember { mutableStateOf(store.snapshot()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<TestScenario?>(null) }
    var retake by remember { mutableStateOf<TestScenario?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }
    var confirmBenchmark by remember { mutableStateOf(false) }
    var confirmExposure by remember { mutableStateOf(false) }
    val exposure = container.exposureBenchmark
    var exposureCount by remember { mutableStateOf(exposure.availableCount()) }
    var exposureResults by remember { mutableStateOf(exposure.hasResults()) }

    val importModels = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val count = exposure.importPack(uri)
                    exposureCount = exposure.availableCount()
                    message = "$count modelos de pesquisa importados. Não serão usados pelo Auto."
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { message = "Pacote recusado: " + (e.message ?: e.javaClass.simpleName) }
                finally { busy = false }
            }
        }
    }
    val exportExposure = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "w")?.use { exposure.export(it) }
                            ?: error("Destino indisponível")
                    }
                    message = "Comparação exportada."
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { message = "Falha ao exportar: " + e.javaClass.simpleName }
                finally { busy = false }
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { snapshot = store.snapshot() }

    suspend fun diagnose() {
        busy = true
        message = "Executando diagnóstico de hardware e modelos…"
        try {
            store.saveDiagnostics(container.collectPhotoTestDiagnostics())
            snapshot = store.snapshot()
            message = "Diagnóstico salvo. O pacote está pronto para exportação."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            message = "Diagnóstico não concluído: " + e.javaClass.simpleName
        } finally {
            busy = false
        }
    }

    suspend fun runBenchmark() {
        busy = true
        val failures = mutableListOf<String>()
        try {
            val remaining = store.snapshot().slots.filter { !it.completed || it.pending || it.stale }
            for ((index, item) in remaining.withIndex()) {
                val attempt = item.attempt
                if (item.pending && attempt != null && !store.isImported(item.scenario, attempt)) {
                    failures += item.scenario.title + ": captura real pendente"
                    continue
                }
                message = "${index + 1}/${remaining.size} · ${item.scenario.title} · baixando e revelando…"
                try {
                    container.runWebPhotoBenchmark(item.scenario)
                    snapshot = store.snapshot()
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) {
                    failures += item.scenario.title + ": " + (e.message ?: e.javaClass.simpleName)
                    snapshot = store.snapshot()
                }
            }
            if (snapshot.allCompleted) {
                diagnose()
            } else {
                message = "Amostras preservadas. Tente novamente para continuar. " + failures.joinToString("; ")
            }
        } finally { busy = false }
    }

    // Automatically collect once after the last successful sample; retry remains explicit.
    LaunchedEffect(snapshot.allCompleted) {
        if (snapshot.allCompleted && !snapshot.hasDiagnostics && !busy) diagnose()
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "w")?.use { store.exportZip(it) }
                            ?: error("Destino indisponível")
                    }
                    message = "ZIP salvo. Anexe o arquivo à conversa."
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { message = "Falha ao exportar: " + e.javaClass.simpleName }
                finally { busy = false }
            }
        }
    }
    fun start(s: TestScenario) {
        try { onCapture(s, store.newAttempt(s)) }
        catch (e: Exception) { message = "Não foi possível iniciar: " + e.javaClass.simpleName }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Sessão de testes") },
        navigationIcon = { TextButton(onClick = onBack, enabled = !busy) { Text("Voltar") } }) }) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(spacing.s4),
            verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
            item {
                Text("${snapshot.completed} de ${snapshot.slots.size} cenários concluídos", style = MaterialTheme.typography.titleLarge)
                LinearProgressIndicator(progress = { snapshot.completed.toFloat() / snapshot.slots.size },
                    modifier = Modifier.fillMaxWidth().padding(vertical = spacing.s2))
                Text("Use a câmera do Lens ou baixe amostras abertas para preencher os cenários. Os resultados ficam salvos localmente. A revelação usa 100% da saída segura do Auto.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { confirmBenchmark = true },
                    enabled = !snapshot.allCompleted && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (snapshot.slots.any { it.stale }) "Reprocessar as mesmas amostras" else "Baixar e executar testes automáticos")
                }
                Text("Amostras da internet testam a revelação, não a captura física, RAW ou sensores do Poco. Créditos e licenças acompanham o ZIP.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text("As fotos originais podem conter EXIF pessoal. Só compartilhe o ZIP se concordar com o conteúdo.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(snapshot.slots, key = { it.scenario.id }) { item ->
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(spacing.s4), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                        Text(item.scenario.title, style = MaterialTheme.typography.titleMedium)
                        Text(item.scenario.instruction, style = MaterialTheme.typography.bodyMedium)
                        Text(when {
                            item.pending -> "Amostra salva · revelação pendente"
                            item.stale -> "Revelação anterior salva · reprocessamento necessário"
                            item.completed -> "Concluído · armazenado no aparelho"
                            else -> "Pendente"
                        }, style = MaterialTheme.typography.labelMedium)
                        if (item.completed) {
                            TextButton(onClick = { preview = item.scenario }, enabled = !busy) { Text("Ver amostra salva") }
                        }
                        if (item.pending && item.attempt != null) {
                            Button(onClick = { onResumeCapture(item.scenario, item.attempt) }, enabled = !busy,
                                modifier = Modifier.fillMaxWidth()) { Text("Retomar revelação") }
                        }
                        OutlinedButton(onClick = {
                            if (item.completed || item.pending) retake = item.scenario else start(item.scenario)
                        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text(if (item.completed || item.pending) "Refazer captura" else "Capturar foto")
                        }
                    }
                }
            }
            item {
                Text("Comparar modelos de exposição", style = MaterialTheme.typography.titleMedium)
                Text("$exposureCount de 7 variantes disponíveis. A comparação usa as nove fotos da internet já salvas, sem alterar o Auto.")
                OutlinedButton(onClick = { importModels.launch(arrayOf("application/zip", "application/octet-stream")) },
                    enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Importar pacote ONNX de pesquisa") }
                Button(onClick = { confirmExposure = true }, enabled = !busy && snapshot.allCompleted,
                    modifier = Modifier.fillMaxWidth()) { Text("Comparar modelos no aparelho") }
                OutlinedButton(onClick = { exportExposure.launch("Lens_Exposure_Benchmark.zip") },
                    enabled = !busy && exposureResults, modifier = Modifier.fillMaxWidth()) { Text("Exportar comparação ZIP") }
                Text("Somente modelos locais de origem conhecida. Os candidatos ausentes são registrados, não simulados. Nenhuma foto é enviada.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Diagnóstico e pacote final", style = MaterialTheme.typography.titleMedium)
                Text(if (snapshot.hasDiagnostics) "Diagnóstico salvo." else "O diagnóstico completo é executado após concluir as fotos.")
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                OutlinedButton(onClick = { scope.launch { diagnose() } },
                    enabled = snapshot.allCompleted && !busy, modifier = Modifier.fillMaxWidth()) { Text("Executar diagnóstico completo") }
                Button(onClick = { confirmExport = true }, enabled = snapshot.allCompleted && snapshot.hasDiagnostics && !busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Salvar pacote ZIP") }
                TextButton(onClick = { confirmReset = true }, enabled = !busy) { Text("Limpar sessão de testes") }
            }
        }
    }
    preview?.let { scenario ->
        AlertDialog(onDismissRequest = { preview = null }, title = { Text(scenario.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                    Text("Original")
                    AsyncImage(model = store.completedImage(scenario, false), contentDescription = "Foto original",
                        modifier = Modifier.fillMaxWidth().height(180.dp), contentScale = ContentScale.Fit)
                    Text("Resultado automático")
                    AsyncImage(model = store.completedImage(scenario, true), contentDescription = "Foto processada",
                        modifier = Modifier.fillMaxWidth().height(180.dp), contentScale = ContentScale.Fit)
                }
            }, confirmButton = { TextButton(onClick = { preview = null }) { Text("Fechar") } })
    }
    retake?.let { scenario ->
        AlertDialog(onDismissRequest = { retake = null }, title = { Text("Refazer ${scenario.title}?") },
            text = { Text("A amostra anterior concluída só será substituída quando a nova revelação for salva.") },
            confirmButton = { TextButton(onClick = { retake = null; start(scenario) }) { Text("Refazer") } },
            dismissButton = { TextButton(onClick = { retake = null }) { Text("Cancelar") } })
    }
    if (confirmExposure) AlertDialog(
        onDismissRequest = { confirmExposure = false },
        title = { Text("Comparar modelos de exposição?") },
        text = { Text("Executa as variantes disponíveis em CPU ONNX, uma por vez, e guarda a saída do modelo, a aplicação em resolução nativa e a saída aprovada. Modelos importados são apenas para pesquisa local, use somente pesos cuja licença permite seu teste. Não altera as fotos anteriores. Reserve espaço livre e mantenha a tela aberta.") },
        confirmButton = { TextButton(onClick = {
            confirmExposure = false
            busy = true
            scope.launch {
                try {
                    exposure.run { status -> withContext(Dispatchers.Main) { message = status } }
                    exposureResults = exposure.hasResults()
                    message = "Comparação concluída. Exporte o ZIP para verificar resultados e modelos ausentes."
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { message = "Comparação interrompida: " + (e.message ?: e.javaClass.simpleName) }
                finally { busy = false }
            }
        }) { Text("Executar") } },
        dismissButton = { TextButton(onClick = { confirmExposure = false }) { Text("Cancelar") } }
    )
    if (confirmBenchmark) AlertDialog(
        onDismissRequest = { confirmBenchmark = false },
        title = { Text("Executar benchmark automático?") },
        text = { Text("Usa os JPEGs salvos, ou baixa os que faltam, e revela um por vez neste aparelho. Amostras da revisão anterior permanecem até a nova revelação ser salva. Use Wi-Fi; nenhum dado é enviado. Se sair da tela, execute novamente para retomar.") },
        confirmButton = { TextButton(onClick = { confirmBenchmark = false; scope.launch { runBenchmark() } }) { Text("Executar") } },
        dismissButton = { TextButton(onClick = { confirmBenchmark = false }) { Text("Cancelar") } },
    )
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text("Limpar sessão?") },
        text = { Text("Remove apenas as amostras privadas desta sessão. Não remove fotos da galeria, modelos ou preferências.") },
        confirmButton = { TextButton(onClick = {
            confirmReset = false; busy = true
            scope.launch { try { store.reset(); snapshot = store.snapshot(); message = null } finally { busy = false } }
        }) { Text("Limpar") } }, dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancelar") } })
    if (confirmExport) AlertDialog(onDismissRequest = { confirmExport = false }, title = { Text("Exportar fotos e diagnóstico?") },
        text = { Text("O ZIP contém fotos originais, resultados, candidatos de teste antes da validação e dados técnicos do aparelho. Revise o conteúdo antes de compartilhar. Nenhum envio automático será feito.") },
        confirmButton = { TextButton(onClick = { confirmExport = false; try { exporter.launch("Lens_Test_Session.zip") } catch (_: Exception) { message = "Seletor de arquivos indisponível." } }) { Text("Salvar ZIP") } },
        dismissButton = { TextButton(onClick = { confirmExport = false }) { Text("Cancelar") } })
}
