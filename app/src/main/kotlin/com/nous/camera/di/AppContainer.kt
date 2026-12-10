package com.nous.camera.di

import android.content.Context
import kotlinx.coroutines.flow.first
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.nous.camera.core.database.NousDatabase
import com.nous.camera.core.database.RoomPhotoRepository
import com.nous.camera.core.datastore.DataStorePreferencesRepository
import com.nous.camera.core.media.ExifBitmapLoader
import com.nous.camera.core.media.MediaStorePhotoSaver
import com.nous.camera.core.media.ProcessingDiagnosticExporter
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.core.model.repository.MediaLoader
import com.nous.camera.core.model.repository.MediaSaver
import com.nous.camera.core.model.repository.PhotoRepository
import com.nous.camera.core.model.repository.PreferencesRepository
import com.nous.camera.engine.DefaultPhotoEnhancementOrchestrator
import com.nous.camera.engine.analyzer.DefaultImageAnalyzer
import com.nous.camera.engine.analyzer.LiteRtSubjectSegmenter
import com.nous.camera.engine.analyzer.MlKitFaceAnalyzer
import com.nous.camera.engine.decision.DecisionEngine
import com.nous.camera.engine.modelhub.HuggingFaceModelRepository
import com.nous.camera.engine.quality.DefaultQualityValidator
import com.nous.camera.engine.raw.RawCapturePayloadStore
import com.nous.camera.engine.raw.HdrPlusRawBurstBitmapProcessor
import com.nous.camera.engine.router.DefaultEnhancementRouter
import com.nous.camera.engine.router.AdaptivePhotoNetRunner
import com.nous.camera.engine.router.LiteRtVdsrDetailRunner
import com.nous.camera.engine.router.LiteRtZeroDceRunner
import com.nous.camera.engine.router.OnnxAdaptive3dLutRunner
import com.nous.camera.engine.router.OnnxCodeFormerRunner
import com.nous.camera.engine.router.OnnxDepthEstimatorRunner
import com.nous.camera.engine.router.OnnxFaceIdentityValidator
import com.nous.camera.engine.router.OnnxIatExposureRunner
import com.nous.camera.engine.router.OnnxNightEnhancerRunner
import com.nous.camera.engine.router.OnnxTextureSynthesisRunner
import com.nous.camera.feature.camera.CameraViewModel
import com.nous.camera.feature.reveal.RevealViewModel
import com.nous.camera.feature.roll.RollViewModel
import com.nous.camera.feature.settings.SettingsViewModel

/**
 * Container manual de dependências offline do NOUS-Camera.
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val database: NousDatabase by lazy {
        NousDatabase.create(appContext)
    }

    val photoRepository: PhotoRepository by lazy {
        RoomPhotoRepository(database.photoRecordDao())
    }

    val preferencesRepository: PreferencesRepository by lazy {
        DataStorePreferencesRepository(appContext)
    }

    val mediaLoader: MediaLoader by lazy {
        ExifBitmapLoader(appContext)
    }

    val mediaStorePhotoSaver: MediaStorePhotoSaver by lazy {
        MediaStorePhotoSaver(appContext)
    }

    val processingDiagnosticExporter: ProcessingDiagnosticExporter by lazy {
        ProcessingDiagnosticExporter(appContext)
    }

    val mediaSaver: MediaSaver
        get() = mediaStorePhotoSaver

    val rawCapturePayloadStore: RawCapturePayloadStore by lazy {
        RawCapturePayloadStore()
    }

    val rawBurstBitmapProcessor: HdrPlusRawBurstBitmapProcessor by lazy {
        HdrPlusRawBurstBitmapProcessor(appContext)
    }

    val modelDownloadRepository: HuggingFaceModelRepository by lazy {
        HuggingFaceModelRepository(
            context = appContext,
            onBeforeDelete = { modelId ->
                when (modelId) {
                    NeuralModelId.ADAPTIVE_PHOTO_NET_INT8 -> adaptivePhotoNetRunner.invalidateLoadedModel()
                    NeuralModelId.ZERO_DCE_FP16 -> zeroDceRunner.invalidateLoadedModel()
                    NeuralModelId.VDSR_DETAIL_FP16 -> vdsrRunner.invalidateLoadedModel()
                    NeuralModelId.U2NET_MATTING_FP16 -> subjectSegmenter.invalidateLoadedModel()
                    NeuralModelId.IAT_EXPOSURE -> onnxIatExposureRunner.invalidateLoadedModel()
                    NeuralModelId.HVI_CIDNET_GENERALIZATION -> onnxNightEnhancerRunner.invalidateLoadedModel()
                    NeuralModelId.ADAPTIVE_3DLUT -> onnxAdaptive3dLutRunner.invalidateLoadedModel()
                    NeuralModelId.DEPTH_ANYTHING_V2_SMALL -> onnxDepthEstimatorRunner.invalidateLoadedModel()
                    NeuralModelId.CODEFORMER_FP16 -> onnxCodeFormerRunner.invalidateLoadedModel()
                    NeuralModelId.MOBILEFACENET_INT8 -> onnxFaceIdentityValidator.invalidateLoadedModel()
                    else -> {}
                }
            },
        )
    }

    val faceAnalyzer: MlKitFaceAnalyzer by lazy {
        MlKitFaceAnalyzer()
    }

    val adaptivePhotoNetRunner: AdaptivePhotoNetRunner by lazy {
        AdaptivePhotoNetRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.ADAPTIVE_PHOTO_NET_INT8)
            },
        )
    }

    val subjectSegmenter: LiteRtSubjectSegmenter by lazy {
        LiteRtSubjectSegmenter(
            context = appContext,
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.U2NET_MATTING_FP16)
            },
        )
    }

    val imageAnalyzer: ImageAnalyzer by lazy {
        DefaultImageAnalyzer(
            faceAnalyzer = faceAnalyzer,
            subjectSegmenter = subjectSegmenter,
            adaptivePhotoNetRunner = adaptivePhotoNetRunner,
            depthEstimatorRunner = onnxDepthEstimatorRunner,
        )
    }

    val decisionEngine: DecisionEngine by lazy {
        DecisionEngine(
            nightRestorationAvailable = { onnxNightEnhancerRunner.isAvailable() },
        )
    }

    val zeroDceRunner: LiteRtZeroDceRunner by lazy {
        LiteRtZeroDceRunner(
            context = appContext,
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.ZERO_DCE_FP16)
            },
        )
    }

    val vdsrRunner: LiteRtVdsrDetailRunner by lazy {
        LiteRtVdsrDetailRunner(
            context = appContext,
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.VDSR_DETAIL_FP16)
            },
        )
    }

    val onnxIatExposureRunner: OnnxIatExposureRunner by lazy {
        OnnxIatExposureRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.IAT_EXPOSURE)
            },
        )
    }

    val onnxNightEnhancerRunner: OnnxNightEnhancerRunner by lazy {
        OnnxNightEnhancerRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.HVI_CIDNET_GENERALIZATION)
            },
            assetAvailable = {
                appContext.assets.list("models").orEmpty()
                    .contains(NeuralModelId.HVI_CIDNET_GENERALIZATION.fileName)
            },
            ensureModelPath = {
                modelDownloadRepository.ensureBundledModelAvailable(
                    NeuralModelId.HVI_CIDNET_GENERALIZATION,
                )
            },
        )
    }

    val onnxAdaptive3dLutRunner: OnnxAdaptive3dLutRunner by lazy {
        OnnxAdaptive3dLutRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.ADAPTIVE_3DLUT)
            },
        )
    }

    val onnxTextureSynthesisRunner: OnnxTextureSynthesisRunner by lazy {
        OnnxTextureSynthesisRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.VDSR_DETAIL_FP16)
            },
        )
    }

    val onnxCodeFormerRunner: OnnxCodeFormerRunner by lazy {
        OnnxCodeFormerRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.CODEFORMER_FP16)
            },
        )
    }

    val onnxDepthEstimatorRunner: OnnxDepthEstimatorRunner by lazy {
        OnnxDepthEstimatorRunner(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.DEPTH_ANYTHING_V2_SMALL)
            },
        )
    }

    val onnxFaceIdentityValidator: OnnxFaceIdentityValidator by lazy {
        OnnxFaceIdentityValidator(
            resolveModelPath = {
                modelDownloadRepository.resolveInstalledModelPath(NeuralModelId.MOBILEFACENET_INT8)
            },
        )
    }

    val enhancementRouter: EnhancementRouter by lazy {
        DefaultEnhancementRouter(
            zeroDceRunner = zeroDceRunner,
            vdsrRunner = vdsrRunner,
            onnxIatExposureRunner = onnxIatExposureRunner,
            onnxAdaptive3dLutRunner = onnxAdaptive3dLutRunner,
            onnxTextureSynthesisRunner = onnxTextureSynthesisRunner,
            onnxCodeFormerRunner = onnxCodeFormerRunner,
            onnxDepthEstimatorRunner = onnxDepthEstimatorRunner,
            onnxFaceIdentityValidator = onnxFaceIdentityValidator,
            onnxNightEnhancerRunner = onnxNightEnhancerRunner,
        )
    }

    val qualityValidator: QualityValidator by lazy {
        DefaultQualityValidator(onnxFaceIdentityValidator = onnxFaceIdentityValidator)
    }

    val orchestrator: PhotoEnhancementOrchestrator by lazy {
        DefaultPhotoEnhancementOrchestrator(
            imageAnalyzer = imageAnalyzer,
            decisionEngine = decisionEngine,
            enhancementRouter = enhancementRouter,
            qualityValidator = qualityValidator,
            rawBurstProcessor = rawBurstBitmapProcessor,
        )
    }

    val deviceModel: String by lazy {
        resolveRealDeviceModel()
    }

    val photoTestSession by lazy { com.nous.camera.feature.tests.PhotoTestSessionStore(appContext) }
    internal val exposureBenchmark by lazy { com.nous.camera.feature.tests.ExposureBenchmarkLab(appContext, this) }

    fun cameraViewModelFactory(
        testScenario: String? = null,
        testAttempt: String? = null,
    ): ViewModelProvider.Factory = singleFactory {
        CameraViewModel(
            imageAnalyzer = imageAnalyzer,
            photoRepository = photoRepository,
            preferencesRepository = preferencesRepository,
            createTempCaptureFile = if (testScenario != null && testAttempt != null) ({
                photoTestSession.captureFile(com.nous.camera.feature.tests.TestScenario.fromId(testScenario), testAttempt)
            }) else mediaStorePhotoSaver::createTempCaptureFile,
        )
    }

    private val diagnosticHistory by lazy { com.nous.camera.feature.settings.DeviceDiagnosticHistory(appContext) }

    fun revealViewModelFactory(
        sourceUriString: String,
        isImported: Boolean,
        testScenario: String? = null,
        testAttempt: String? = null,
    ): ViewModelProvider.Factory = singleFactory {
        RevealViewModel(
            sourceUriString = sourceUriString,
            isImported = isImported,
            rawCapturePayloadStore = rawCapturePayloadStore,
            mediaLoader = mediaLoader,
            mediaSaver = mediaSaver,
            orchestrator = orchestrator,
            photoRepository = photoRepository,
            preferencesRepository = preferencesRepository,
            diagnosticExporter = processingDiagnosticExporter,
            recordDiagnostic = { uri, imported, result, raw -> diagnosticHistory.record(uri, imported, result, raw) },
            persistTestResult = if (testScenario != null && testAttempt != null) ({ uri, result, raw ->
                val metadata = diagnosticHistory.record(uri, isImported, result, raw)
                photoTestSession.complete(com.nous.camera.feature.tests.TestScenario.fromId(testScenario), testAttempt, result, metadata)
            }) else null,
        )
    }

    /** Same JPEG reveal pipeline as RevealViewModel; no simulated RAW or camera EXIF. */
    suspend fun runWebPhotoBenchmark(scenario: com.nous.camera.feature.tests.TestScenario) {
        val attempt = photoTestSession.importBenchmark(scenario)
        val uri = android.net.Uri.parse(photoTestSession.source(scenario, attempt))
        val buffers = mediaLoader.loadPhoto(uri)
        var result: com.nous.camera.core.model.EnhancementResult? = null
        try {
            val output = (orchestrator as DefaultPhotoEnhancementOrchestrator).enhanceForBenchmark(buffers.nativeBitmap, buffers.previewBitmap)
            result = output
            val metadata = diagnosticHistory.record(uri, true, output, null)
            photoTestSession.complete(scenario, attempt, output, metadata)
        } finally {
            // The batch owns these bitmaps; unlike the reveal screen, nothing displays them.
            val owned = listOfNotNull(buffers.nativeBitmap, buffers.previewBitmap,
                result?.nativeOriginal, result?.nativeEnhanced, result?.originalPreview, result?.enhancedPreview)
            owned.distinct().forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    fun rollViewModelFactory(): ViewModelProvider.Factory = singleFactory {
        RollViewModel(
            photoRepository = photoRepository,
        )
    }

    suspend fun collectPhotoTestDiagnostics(): String =
        com.nous.camera.feature.settings.DeviceDiagnosticsCollector.collect(
            appContext,
            modelDownloadRepository.modelsState.value,
            preferencesRepository.preferences.first().hardwareTelemetry,
            extensionProbe = { com.nous.camera.feature.settings.DeviceDiagnosticProbes.extensions(appContext) },
            benchmark = { com.nous.camera.feature.settings.DeviceDiagnosticProbes.benchmark(this@AppContainer) },
            history = { diagnosticHistory.snapshot() },
        )

    fun settingsViewModelFactory(): ViewModelProvider.Factory = singleFactory {
        SettingsViewModel(
            preferencesRepository = preferencesRepository,
            deviceModel = deviceModel,
            modelDownloadRepository = modelDownloadRepository,
            collectDeviceDiagnostics = { models, telemetry, benchmark ->
                com.nous.camera.feature.settings.DeviceDiagnosticsCollector.collect(
                    appContext, models, telemetry,
                    extensionProbe = { com.nous.camera.feature.settings.DeviceDiagnosticProbes.extensions(appContext) },
                    benchmark = if (benchmark) ({ com.nous.camera.feature.settings.DeviceDiagnosticProbes.benchmark(this@AppContainer) }) else null,
                    history = { diagnosticHistory.snapshot() },
                )
            },
            clearDiagnosticHistory = { diagnosticHistory.clear() },
        )
    }

    private inline fun <reified T : ViewModel> singleFactory(
        crossinline creator: () -> T,
    ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
            return creator() as VM
        }
    }

    private fun resolveRealDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isBlank() -> manufacturer
            manufacturer.isBlank() -> model
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }
}
