package com.nous.camera.feature.camera

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nous.camera.core.autocapture.AutoCaptureCoordinator
import com.nous.camera.core.database.AutoCaptureJobState
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.components.CameraPermissionDeniedCard
import com.nous.camera.core.designsystem.components.CameraPermissionPrimingCard
import com.nous.camera.core.designsystem.components.NousErrorState
import com.nous.camera.core.designsystem.components.NousWordmark
import com.nous.camera.core.designsystem.components.ShutterButton
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.rememberIsReducedMotion
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.designsystem.telemetryTypography
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.SceneProfile
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/**
 * Tela principal do visor óptico (CameraScreen) integrada ao CameraX,
 * diagnóstico ao vivo em 4 fps e importação via Photo Picker.
 */
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    autoCaptureCoordinator: AutoCaptureCoordinator,
    onPhotoReadyForReveal: (uri: String, isImported: Boolean) -> Unit,
    onOpenRoll: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val latestPhoto by viewModel.latestPhoto.collectAsStateWithLifecycle()
    val showFramingGrid by viewModel.showFramingGrid.collectAsStateWithLifecycle()
    var pendingLegacyPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val currentOnPhotoReady by rememberUpdatedState(onPhotoReadyForReveal)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val activity = context.findActivity()
        val shouldShowRationale = if (granted || activity == null) {
            false
        } else {
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.CAMERA,
            )
        }
        viewModel.onPermissionResult(
            granted = granted,
            shouldShowRationale = shouldShowRationale,
        )
    }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        val action = pendingLegacyPermissionAction
        pendingLegacyPermissionAction = null
        action?.invoke()
    }

    val pickVisualMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { selectedUri ->
        if (selectedUri != null) {
            currentOnPhotoReady(selectedUri.toString(), true)
        }
    }

    LaunchedEffect(autoCaptureCoordinator) {
        autoCaptureCoordinator.latest.collect { status ->
            if (status == null) return@collect
            val currentJobId = when (val state = viewModel.uiState.value) {
                is CameraUiState.Ready -> state.autoCaptureJobId
                is CameraUiState.Capturing -> state.autoCaptureJobId
                else -> null
            }
            if (currentJobId == null) {
                viewModel.onAutoCaptureJobQueued(status.id)
            } else if (status.id != currentJobId) {
                return@collect
            }
            status.originalUri?.let { source ->
                viewModel.onAutoCaptureSourceRetained(source, status.thumbnailUri)
            }
            when (status.state) {
                AutoCaptureJobState.SAVED,
                AutoCaptureJobState.FALLBACK_SAVED -> status.outputUri?.let { uri ->
                    viewModel.onAutoCaptureSaved(
                        savedUri = uri,
                        revealUri = status.originalUri ?: uri,
                    )
                }
                AutoCaptureJobState.FAILED -> viewModel.onAutoCaptureFailed(
                    if (needsLegacyWritePermission(context)) {
                        "A foto ficou guardada neste dispositivo, mas não foi publicada na galeria. Toque em Tentar novamente para permitir o salvamento."
                    } else {
                        status.errorMessage ?: "A foto ficou guardada neste dispositivo, mas não foi possível publicá-la na galeria."
                    },
                )
                AutoCaptureJobState.QUEUED,
                AutoCaptureJobState.PROCESSING -> Unit
            }
        }
    }

    LaunchedEffect(Unit) {
        val isGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (isGranted) {
            viewModel.onPermissionResult(granted = true, shouldShowRationale = false)
        } else if (uiState is CameraUiState.Initializing) {
            // Mostra o cartão contextual antes do prompt do sistema operacional.
            viewModel.onPermissionResult(granted = false, shouldShowRationale = true)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val isGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (isGranted) {
            viewModel.onPermissionResult(granted = true, shouldShowRationale = false)
        }
    }

    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { boundProvider?.unbindAll() }
            boundCamera = null
            imageCapture = null
            analysisExecutor.shutdown()
            captureExecutor.shutdown()
        }
    }

    val activeLensFacing = when (val state = uiState) {
        is CameraUiState.Ready -> state.lensFacing
        is CameraUiState.Capturing -> state.lensFacing
        else -> null
    }
    val activeFlashMode = when (val state = uiState) {
        is CameraUiState.Ready -> state.flashMode
        is CameraUiState.Capturing -> state.flashMode
        else -> CameraFlashMode.AUTO
    }
    val activeExposureBiasIndex = when (val state = uiState) {
        is CameraUiState.Ready -> state.exposureBiasIndex
        is CameraUiState.Capturing -> state.exposureBiasIndex
        else -> 0
    }
    val rebindGeneration = 0

    LaunchedEffect(activeLensFacing, rebindGeneration, lifecycleOwner) {
        val lensFacing = activeLensFacing ?: return@LaunchedEffect
        val selector = when (lensFacing) {
            CameraLensFacing.BACK -> CameraSelector.DEFAULT_BACK_CAMERA
            CameraLensFacing.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
        }

        val cameraProvider = try {
            awaitCameraProvider(context)
        } catch (error: Throwable) {
            viewModel.onHardwareError(
                error.message ?: "Não foi possível inicializar o serviço de câmera.",
            )
            return@LaunchedEffect
        }
        boundProvider = cameraProvider

        val preview = Preview.Builder()
            .build()
            .also { it.surfaceProvider = previewView.surfaceProvider }

        val captureUseCaseBuilder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(activeFlashMode.toCameraXFlashMode())
        val captureUseCase = captureUseCaseBuilder.build()

        val analysisUseCase = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(LIVE_ANALYSIS_WIDTH, LIVE_ANALYSIS_HEIGHT),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build(),
            )
            .build()

        var lastAnalyzedMs = 0L
        var reusableLumaBuffer = ByteArray(0)
        var reusableNv21Buffer = ByteArray(0)
        analysisUseCase.setAnalyzer(analysisExecutor) { imageProxy ->
            imageProxy.use { proxy ->
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastAnalyzedMs < LIVE_FRAME_INTERVAL_MS) {
                    return@use
                }
                lastAnalyzedMs = nowMs
                val frameWidth = proxy.width
                val frameHeight = proxy.height
                val requiredLumaSize = frameWidth * frameHeight
                if (frameWidth <= 0 || frameHeight <= 0 || requiredLumaSize <= 0) return@use
                val planes = proxy.planes
                val yPlane = planes.getOrNull(0) ?: return@use
                if (reusableLumaBuffer.size != requiredLumaSize) {
                    reusableLumaBuffer = ByteArray(requiredLumaSize)
                }
                extractPackedLuma(
                    buffer = yPlane.buffer,
                    width = frameWidth,
                    height = frameHeight,
                    rowStride = yPlane.rowStride,
                    pixelStride = yPlane.pixelStride,
                    out = reusableLumaBuffer,
                )
                val lumaCopy = reusableLumaBuffer.copyOf()
                if (planes.size >= 3) {
                    val chromaWidth = (frameWidth + 1) / 2
                    val chromaHeight = (frameHeight + 1) / 2
                    val requiredNv21Size = requiredLumaSize + chromaWidth * chromaHeight * 2
                    if (reusableNv21Buffer.size != requiredNv21Size) {
                        reusableNv21Buffer = ByteArray(requiredNv21Size)
                    }
                    extractPackedNv21(
                        packedLuma = reusableLumaBuffer,
                        uBuffer = planes[1].buffer,
                        uRowStride = planes[1].rowStride,
                        uPixelStride = planes[1].pixelStride,
                        vBuffer = planes[2].buffer,
                        vRowStride = planes[2].rowStride,
                        vPixelStride = planes[2].pixelStride,
                        width = frameWidth,
                        height = frameHeight,
                        out = reusableNv21Buffer,
                    )
                    val nv21Copy = reusableNv21Buffer.copyOf()
                    viewModel.onLiveFrameAnalyzed(
                        nv21Bytes = nv21Copy,
                        lumaBytes = lumaCopy,
                        width = frameWidth,
                        height = frameHeight,
                        rotationDegrees = proxy.imageInfo.rotationDegrees,
                        isFrontCamera = activeLensFacing == CameraLensFacing.FRONT,
                    )
                } else {
                    viewModel.onLiveFrameAnalyzed(
                        lumaBytes = lumaCopy,
                        width = frameWidth,
                        height = frameHeight,
                        rotationDegrees = proxy.imageInfo.rotationDegrees,
                    )
                }
            }
        }

        try {
            cameraProvider.unbindAll()
            val camera = cameraProvider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview,
                captureUseCase,
                analysisUseCase,
            )
            boundCamera = camera
            imageCapture = captureUseCase

            val exposureState = camera.cameraInfo.exposureState
            if (exposureState.isExposureCompensationSupported) {
                viewModel.onExposureCapabilitiesUpdated(
                    minIndex = exposureState.exposureCompensationRange.lower,
                    maxIndex = exposureState.exposureCompensationRange.upper,
                    stepEv = exposureState.exposureCompensationStep.toFloat(),
                )
            }
        } catch (error: Throwable) {
            boundCamera = null
            imageCapture = null
            viewModel.onHardwareError(
                error.message ?: "A câmera pode estar em uso por outro aplicativo.",
            )
        }
    }

    DisposableEffect(context, activeLensFacing) {
        onDispose {
            if (activeLensFacing == null) {
                boundCamera = null
                imageCapture = null
            }
        }
    }

    LaunchedEffect(activeFlashMode, imageCapture) {
        imageCapture?.flashMode = activeFlashMode.toCameraXFlashMode()
    }

    LaunchedEffect(activeExposureBiasIndex, boundCamera) {
        val camera = boundCamera ?: return@LaunchedEffect
        val exposureState = camera.cameraInfo.exposureState
        if (exposureState.isExposureCompensationSupported) {
            val range = exposureState.exposureCompensationRange
            val clamped = activeExposureBiasIndex.coerceIn(range.lower, range.upper)
            camera.cameraControl.setExposureCompensationIndex(clamped)
        }
    }

    CameraScreenContent(
        uiState = uiState,
        latestPhoto = latestPhoto,
        showFramingGrid = showFramingGrid,
        onGrantPermissionClick = {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        },
        onOpenAppSettingsClick = {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            )
            context.startActivity(intent)
        },
        onImportFromGalleryClick = {
            pickVisualMediaLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onCycleFlashMode = viewModel::onCycleFlashMode,
        onToggleCameraLens = viewModel::onToggleCameraLens,
        onOpenRoll = onOpenRoll,
        onOpenSettings = onOpenSettings,
        onTapToFocus = { normX, normY, tapX, tapY ->
            viewModel.onFocusTriggered(normX, normY)
            val camera = boundCamera ?: return@CameraScreenContent
            val point = previewView.meteringPointFactory.createPoint(tapX, tapY)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
            )
                .setAutoCancelDuration(FOCUS_METERING_DURATION_SEC, TimeUnit.SECONDS)
                .build()
            camera.cameraControl.startFocusAndMetering(action)
        },
        onExposureBiasChange = viewModel::onExposureBiasChange,
        onDismissCaptureError = viewModel::onDismissCaptureError,
        onDismissAutoCaptureError = viewModel::onDismissAutoCaptureError,
        onRetryAutoCapture = {
            val jobId = when (val state = viewModel.uiState.value) {
                is CameraUiState.Ready -> state.autoCaptureJobId
                is CameraUiState.Capturing -> state.autoCaptureJobId
                else -> null
            }
            val coordinator = autoCaptureCoordinator
            if (jobId != null) {
                val retry = {
                    viewModel.onAutoCaptureRetryStarted()
                    coordinator.retry(jobId)
                }
                if (needsLegacyWritePermission(context)) {
                    pendingLegacyPermissionAction = retry
                    legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else {
                    retry()
                }
            }
        },
        onOpenLatestCapture = { uri -> currentOnPhotoReady(uri, false) },
        onShutterClick = {
            val captureJpeg: () -> Unit = captureJpeg@{
            val capture = imageCapture
            val readyUiState = uiState as? CameraUiState.Ready ?: return@captureJpeg
            if (capture == null) {
                return@captureJpeg
            }
            val (tempFile, contentUri) = try {
                viewModel.createCaptureFile()
            } catch (error: Throwable) {
                viewModel.onCaptureFailed(
                    error.message ?: "Não foi possível criar arquivo temporário de captura.",
                )
                return@captureJpeg
            }
            viewModel.onCaptureStarted()
            val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
            capture.takePicture(
                outputOptions,
                captureExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        val jpegUri = contentUri.toString()
                        mainExecutor.execute {
                            viewModel.onJpegCaptureSaved(jpegUri)
                            viewModel.onAutoCaptureJobQueued(
                                autoCaptureCoordinator.enqueue(contentUri).id,
                            )
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        runCatching { tempFile.delete() }
                        mainExecutor.execute {
                            viewModel.onCaptureFailed(
                                exception.message ?: "Falha ao capturar fotografia.",
                            )
                        }
                    }
                },
            )
            }
            if (needsLegacyWritePermission(context)) {
                pendingLegacyPermissionAction = captureJpeg
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                captureJpeg()
            }
        },
        onRetryCamera = viewModel::onRetryCamera,
        modifier = modifier,
        viewfinderContent = {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
        },
    )
}

/**
 * Conteúdo stateless do visor óptico cobrindo todos os estados explícitos de UI.
 */
@Composable
fun CameraScreenContent(
    uiState: CameraUiState,
    latestPhoto: PhotoRecord?,
    showFramingGrid: Boolean,
    onGrantPermissionClick: () -> Unit,
    onOpenAppSettingsClick: () -> Unit,
    onImportFromGalleryClick: () -> Unit,
    onCycleFlashMode: () -> Unit,
    onToggleCameraLens: () -> Unit,
    onOpenRoll: () -> Unit,
    onOpenSettings: () -> Unit,
    onTapToFocus: (normalizedX: Float, normalizedY: Float, rawX: Float, rawY: Float) -> Unit,
    onExposureBiasChange: (Int) -> Unit,
    onDismissCaptureError: () -> Unit,
    onDismissAutoCaptureError: () -> Unit = {},
    onRetryAutoCapture: () -> Unit = {},
    onOpenLatestCapture: (String) -> Unit = {},
    onShutterClick: () -> Unit,
    onRetryCamera: () -> Unit,
    modifier: Modifier = Modifier,
    viewfinderContent: @Composable () -> Unit = {},
) {
    val spacing = MaterialTheme.spacing

    when (uiState) {
        CameraUiState.PermissionPriming -> {
            PermissionStateBackdrop(modifier = modifier) {
                CameraPermissionPrimingCard(
                    onGrantClick = onGrantPermissionClick,
                    onImportClick = onImportFromGalleryClick,
                )
            }
        }

        CameraUiState.PermissionDenied -> {
            PermissionStateBackdrop(modifier = modifier) {
                CameraPermissionDeniedCard(
                    onOpenSettingsClick = onOpenAppSettingsClick,
                    onImportFromGalleryClick = onImportFromGalleryClick,
                )
            }
        }

        is CameraUiState.HardwareError -> {
            PermissionStateBackdrop(modifier = modifier) {
                NousErrorState(
                    title = "Falha ao acessar a câmera",
                    message = uiState.message,
                    onRetry = onRetryCamera,
                    retryLabel = "Tentar novamente",
                    secondaryLabel = "Importar foto da galeria",
                    onSecondaryAction = onImportFromGalleryClick,
                )
            }
        }

        CameraUiState.Initializing,
        is CameraUiState.Ready,
        is CameraUiState.Capturing -> {
            ActiveViewfinderScaffold(
                uiState = uiState,
                latestPhoto = latestPhoto,
                showFramingGrid = showFramingGrid,
                onCycleFlashMode = onCycleFlashMode,
                onToggleCameraLens = onToggleCameraLens,
                onImportFromGalleryClick = onImportFromGalleryClick,
                onOpenRoll = onOpenRoll,
                onOpenSettings = onOpenSettings,
                onTapToFocus = onTapToFocus,
                onExposureBiasChange = onExposureBiasChange,
                onDismissCaptureError = onDismissCaptureError,
                onDismissAutoCaptureError = onDismissAutoCaptureError,
                onRetryAutoCapture = onRetryAutoCapture,
                onOpenLatestCapture = onOpenLatestCapture,
                onShutterClick = onShutterClick,
                viewfinderContent = viewfinderContent,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun PermissionStateBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = spacing.s6, vertical = spacing.s4),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            NousWordmark(
                modifier = Modifier.align(Alignment.Start),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
        }
    }
}

@Composable
private fun ActiveViewfinderScaffold(
    uiState: CameraUiState,
    latestPhoto: PhotoRecord?,
    showFramingGrid: Boolean,
    onCycleFlashMode: () -> Unit,
    onToggleCameraLens: () -> Unit,
    onImportFromGalleryClick: () -> Unit,
    onOpenRoll: () -> Unit,
    onOpenSettings: () -> Unit,
    onTapToFocus: (normalizedX: Float, normalizedY: Float, rawX: Float, rawY: Float) -> Unit,
    onExposureBiasChange: (Int) -> Unit,
    onDismissCaptureError: () -> Unit,
    onDismissAutoCaptureError: () -> Unit,
    onRetryAutoCapture: () -> Unit,
    onOpenLatestCapture: (String) -> Unit,
    onShutterClick: () -> Unit,
    viewfinderContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors

    val isInitializing = uiState is CameraUiState.Initializing
    val isCapturing = uiState is CameraUiState.Capturing
    val isReady = uiState is CameraUiState.Ready

    val flashMode = when (uiState) {
        is CameraUiState.Ready -> uiState.flashMode
        is CameraUiState.Capturing -> uiState.flashMode
        else -> CameraFlashMode.AUTO
    }
    val lensFacing = when (uiState) {
        is CameraUiState.Ready -> uiState.lensFacing
        is CameraUiState.Capturing -> uiState.lensFacing
        else -> CameraLensFacing.BACK
    }
    val liveSceneHint = when (uiState) {
        is CameraUiState.Ready -> uiState.liveSceneHint
        is CameraUiState.Capturing -> uiState.liveSceneHint
        else -> null
    }
    val focusReticle = when (uiState) {
        is CameraUiState.Ready -> uiState.focusReticle
        is CameraUiState.Capturing -> uiState.focusReticle
        else -> null
    }
    val exposureBiasIndex = when (uiState) {
        is CameraUiState.Ready -> uiState.exposureBiasIndex
        is CameraUiState.Capturing -> uiState.exposureBiasIndex
        else -> 0
    }
    val exposureRange = when (uiState) {
        is CameraUiState.Ready -> uiState.exposureRange
        is CameraUiState.Capturing -> uiState.exposureRange
        else -> CameraUiState.DEFAULT_EXPOSURE_RANGE
    }
    val exposureStepEv = when (uiState) {
        is CameraUiState.Ready -> uiState.exposureStepEv
        is CameraUiState.Capturing -> uiState.exposureStepEv
        else -> CameraUiState.DEFAULT_EXPOSURE_STEP_EV
    }
    val captureErrorMessage = (uiState as? CameraUiState.Ready)?.captureErrorMessage
    val latestCaptureUri = when (uiState) {
        is CameraUiState.Ready -> uiState.latestCaptureUri
        is CameraUiState.Capturing -> uiState.latestCaptureUri
        else -> null
    }
    val latestCaptureSourceUri = when (uiState) {
        is CameraUiState.Ready -> uiState.latestCaptureSourceUri
        is CameraUiState.Capturing -> uiState.latestCaptureSourceUri
        else -> null
    }
    val autoSaveStatus = when (uiState) {
        is CameraUiState.Ready -> uiState.autoSaveStatus
        is CameraUiState.Capturing -> uiState.autoSaveStatus
        else -> AutoSaveStatus.IDLE
    }
    val autoSaveErrorMessage = when (uiState) {
        is CameraUiState.Ready -> uiState.autoSaveErrorMessage
        is CameraUiState.Capturing -> uiState.autoSaveErrorMessage
        else -> null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(opticalColors.scrimStrong),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            CameraTopBar(
                flashMode = flashMode,
                liveSceneHint = liveSceneHint,
                controlsEnabled = isReady,
                onCycleFlashMode = onCycleFlashMode,
                onImportFromGalleryClick = onImportFromGalleryClick,
                onOpenRoll = onOpenRoll,
                onOpenSettings = onOpenSettings,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                ViewfinderSurface(
                    isInitializing = isInitializing,
                    isReady = isReady,
                    showFramingGrid = showFramingGrid,
                    faceBoxes = liveSceneHint?.faceBoxes.orEmpty(),
                    isBacklitPortrait = liveSceneHint?.profile == SceneProfile.BACKLIT_PORTRAIT,
                    focusReticle = focusReticle,
                    onTapToFocus = onTapToFocus,
                    viewfinderContent = viewfinderContent,
                )

                if (captureErrorMessage != null) {
                    CaptureErrorBanner(
                        message = captureErrorMessage,
                        onDismiss = onDismissCaptureError,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = spacing.s4, vertical = spacing.s2),
                    )
                }

                if (autoSaveErrorMessage != null) {
                    CaptureErrorBanner(
                        message = autoSaveErrorMessage,
                        onDismiss = onDismissAutoCaptureError,
                        onRetry = onRetryAutoCapture,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = spacing.s4, vertical = spacing.s2),
                    )
                }

                if (focusReticle != null && focusReticle.isVisible) {
                    ExposureBiasControlBar(
                        exposureIndex = exposureBiasIndex,
                        exposureRange = exposureRange,
                        exposureStepEv = exposureStepEv,
                        enabled = isReady,
                        onExposureBiasChange = onExposureBiasChange,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = spacing.s4, vertical = spacing.s3),
                    )
                }
            }

            CameraBottomDock(
                latestPhoto = latestPhoto,
                latestCaptureUri = latestCaptureUri,
                latestCaptureSourceUri = latestCaptureSourceUri,
                lensFacing = lensFacing,
                isReady = isReady,
                isCapturing = isCapturing,
                autoSaveStatus = autoSaveStatus,
                onOpenLatestCapture = onOpenLatestCapture,
                onShutterClick = onShutterClick,
                onToggleCameraLens = onToggleCameraLens,
            )
        }
    }
}

@Composable
private fun CameraTopBar(
    flashMode: CameraFlashMode,
    liveSceneHint: LiveSceneHint?,
    controlsEnabled: Boolean,
    onCycleFlashMode: () -> Unit,
    onImportFromGalleryClick: () -> Unit,
    onOpenRoll: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors

    val flashIcon = when (flashMode) {
        CameraFlashMode.AUTO -> Icons.Outlined.FlashAuto
        CameraFlashMode.ON -> Icons.Outlined.FlashOn
        CameraFlashMode.OFF -> Icons.Outlined.FlashOff
    }

    val sceneColor = when (liveSceneHint?.profile) {
        SceneProfile.LOW_LIGHT,
        SceneProfile.BACKLIT_PORTRAIT,
        SceneProfile.PORTRAIT_LOW_LIGHT,
        SceneProfile.OVEREXPOSED -> MaterialTheme.colorScheme.primary
        else -> opticalColors.cornerReticle
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(opticalColors.viewfinderOverlay)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .padding(horizontal = spacing.s3, vertical = spacing.s2),
        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onImportFromGalleryClick,
            enabled = controlsEnabled,
            modifier = Modifier
                .sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                )
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Importar foto da galeria"
                },
        ) {
            Icon(
                imageVector = Icons.Outlined.PhotoLibrary,
                contentDescription = null,
                tint = opticalColors.cornerReticle,
            )
        }

        Row(
            modifier = Modifier
                .sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                )
                .clip(MaterialTheme.shapes.medium)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Flash: ${flashMode.label}. Toque para alternar."
                    stateDescription = flashMode.label
                }
                .clickable(enabled = controlsEnabled, onClick = onCycleFlashMode)
                .padding(horizontal = spacing.s2),
            horizontalArrangement = Arrangement.spacedBy(spacing.s1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = flashIcon,
                contentDescription = null,
                tint = if (flashMode == CameraFlashMode.ON) {
                    MaterialTheme.colorScheme.primary
                } else {
                    opticalColors.cornerReticle
                },
                modifier = Modifier.size(OpticalDimensions.iconMedium),
            )
            Text(
                text = flashMode.label,
                style = MaterialTheme.typography.labelLarge,
                color = opticalColors.cornerReticle,
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = liveSceneHint?.label ?: "Análise óptica pronta",
                style = MaterialTheme.typography.labelMedium,
                color = sceneColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            onClick = onOpenRoll,
            modifier = Modifier.sizeIn(
                minWidth = OpticalDimensions.touchTargetMin,
                minHeight = OpticalDimensions.touchTargetMin,
            ),
        ) {
            Icon(
                imageVector = Icons.Outlined.Collections,
                contentDescription = "Abrir Rolo NOUS",
                tint = opticalColors.cornerReticle,
            )
        }

        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier.sizeIn(
                minWidth = OpticalDimensions.touchTargetMin,
                minHeight = OpticalDimensions.touchTargetMin,
            ),
        ) {
            Icon(
                imageVector = Icons.Outlined.Tune,
                contentDescription = "Ajustes e hardware",
                tint = opticalColors.cornerReticle,
            )
        }
    }
}

@Composable
private fun ViewfinderSurface(
    isInitializing: Boolean,
    isReady: Boolean,
    showFramingGrid: Boolean,
    faceBoxes: List<NormalizedRect>,
    isBacklitPortrait: Boolean,
    focusReticle: FocusReticleState?,
    onTapToFocus: (normalizedX: Float, normalizedY: Float, rawX: Float, rawY: Float) -> Unit,
    viewfinderContent: @Composable () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val primaryColor = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .pointerInput(isReady) {
                if (!isReady) return@pointerInput
                detectTapGestures { offset ->
                    val width = viewportSize.width.toFloat()
                    val height = viewportSize.height.toFloat()
                    if (width > 0f && height > 0f) {
                        onTapToFocus(
                            (offset.x / width).coerceIn(0f, 1f),
                            (offset.y / height).coerceIn(0f, 1f),
                            offset.x,
                            offset.y,
                        )
                    }
                }
            },
    ) {
        viewfinderContent()

        if (showFramingGrid && !isInitializing) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val hairlinePx = OpticalDimensions.hairline.toPx()
                val gridColor = opticalColors.cornerReticle.copy(alpha = 0.28f)
                val thirdW = size.width / 3f
                val thirdH = size.height / 3f

                for (i in 1..2) {
                    val x = thirdW * i
                    drawLine(
                        color = gridColor,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = hairlinePx,
                    )
                    val y = thirdH * i
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = hairlinePx,
                    )
                }
            }
        }

        if (faceBoxes.isNotEmpty() && !isInitializing) {
            val faceBracketColor = if (isBacklitPortrait) {
                primaryColor
            } else {
                opticalColors.cornerReticle.copy(alpha = 0.78f)
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val hairlinePx = OpticalDimensions.hairline.toPx()
                val minBracketPx = OpticalDimensions.tickMinorHeight.toPx()
                val maxBracketPx = OpticalDimensions.iconMedium.toPx()

                for (box in faceBoxes) {
                    val left = box.left.coerceIn(0f, 1f) * size.width
                    val top = box.top.coerceIn(0f, 1f) * size.height
                    val right = box.right.coerceIn(0f, 1f) * size.width
                    val bottom = box.bottom.coerceIn(0f, 1f) * size.height
                    val boxW = right - left
                    val boxH = bottom - top
                    if (boxW <= 1f || boxH <= 1f) continue

                    val minSide = minOf(boxW, boxH)
                    val maxAllowed = minSide * 0.42f
                    val bracketLen = (minSide * 0.22f).coerceIn(
                        minimumValue = minOf(minBracketPx, maxAllowed),
                        maximumValue = minOf(maxBracketPx, maxAllowed),
                    )

                    val bracketPath = Path().apply {
                        moveTo(left, top + bracketLen)
                        lineTo(left, top)
                        lineTo(left + bracketLen, top)

                        moveTo(right - bracketLen, top)
                        lineTo(right, top)
                        lineTo(right, top + bracketLen)

                        moveTo(left, bottom - bracketLen)
                        lineTo(left, bottom)
                        lineTo(left + bracketLen, bottom)

                        moveTo(right - bracketLen, bottom)
                        lineTo(right, bottom)
                        lineTo(right, bottom - bracketLen)
                    }
                    drawPath(
                        path = bracketPath,
                        color = faceBracketColor,
                        style = Stroke(width = hairlinePx),
                    )
                }
            }
        }

        if (focusReticle != null && focusReticle.isVisible) {
            val reticleSizePx = with(density) { OpticalDimensions.focusReticleSize.toPx() }
            val maxW = constraints.maxWidth.toFloat()
            val maxH = constraints.maxHeight.toFloat()
            val centerX = focusReticle.normalizedX * maxW
            val centerY = focusReticle.normalizedY * maxH
            val offsetX = (centerX - reticleSizePx * 0.5f)
                .coerceIn(0f, (maxW - reticleSizePx).coerceAtLeast(0f))
                .roundToInt()
            val offsetY = (centerY - reticleSizePx * 0.5f)
                .coerceIn(0f, (maxH - reticleSizePx).coerceAtLeast(0f))
                .roundToInt()

            Canvas(
                modifier = Modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .size(OpticalDimensions.focusReticleSize),
            ) {
                val strokePx = OpticalDimensions.hairline.toPx()
                val bracketPx = OpticalDimensions.reticleBracketLength.toPx()
                val w = size.width
                val h = size.height

                val bracketPath = Path().apply {
                    moveTo(0f, bracketPx)
                    lineTo(0f, 0f)
                    lineTo(bracketPx, 0f)

                    moveTo(w - bracketPx, 0f)
                    lineTo(w, 0f)
                    lineTo(w, bracketPx)

                    moveTo(0f, h - bracketPx)
                    lineTo(0f, h)
                    lineTo(bracketPx, h)

                    moveTo(w - bracketPx, h)
                    lineTo(w, h)
                    lineTo(w, h - bracketPx)
                }
                drawPath(
                    path = bracketPath,
                    color = primaryColor,
                    style = Stroke(width = strokePx),
                )
                drawCircle(
                    color = primaryColor,
                    radius = strokePx * 2f,
                    center = Offset(w * 0.5f, h * 0.5f),
                )
            }
        }

        if (isInitializing) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(opticalColors.scrimStrong),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(spacing.s2),
                ) {
                    NousWordmark()
                    Text(
                        text = "Iniciando sensor óptico...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = opticalColors.cornerReticle,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExposureBiasControlBar(
    exposureIndex: Int,
    exposureRange: IntRange,
    exposureStepEv: Float,
    enabled: Boolean,
    onExposureBiasChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val evValue = exposureIndex * exposureStepEv
    val formattedEv = String.format(Locale.US, "%+.1f EV", evValue)

    Surface(
        modifier = modifier,
        color = opticalColors.viewfinderOverlay,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = spacing.s2, vertical = spacing.s1),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { onExposureBiasChange(exposureIndex - 1) },
                enabled = enabled && exposureIndex > exposureRange.first,
                modifier = Modifier.sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = "Reduzir compensação de exposição",
                    tint = opticalColors.cornerReticle,
                )
            }

            Text(
                text = formattedEv,
                style = MaterialTheme.telemetryTypography.telemetryMedium,
                color = if (exposureIndex == 0) {
                    opticalColors.cornerReticle
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier
                    .padding(horizontal = spacing.s1)
                    .semantics {
                        contentDescription = "Compensação de exposição $formattedEv"
                    },
            )

            IconButton(
                onClick = { onExposureBiasChange(exposureIndex + 1) },
                enabled = enabled && exposureIndex < exposureRange.last,
                modifier = Modifier.sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Aumentar compensação de exposição",
                    tint = opticalColors.cornerReticle,
                )
            }
        }
    }
}

@Composable
private fun CaptureErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = opticalColors.scrimStrong,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = opticalColors.negativeTone,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s3, vertical = spacing.s2),
            verticalArrangement = Arrangement.spacedBy(spacing.s1),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = opticalColors.cornerReticle,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRetry != null) {
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.sizeIn(
                            minWidth = OpticalDimensions.touchTargetMin,
                            minHeight = OpticalDimensions.touchTargetMin,
                        ),
                    ) {
                        Text(
                            text = "Tentar novamente",
                            style = MaterialTheme.typography.labelLarge,
                            color = opticalColors.cornerReticle,
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.sizeIn(
                        minWidth = OpticalDimensions.touchTargetMin,
                        minHeight = OpticalDimensions.touchTargetMin,
                    ),
                ) {
                    Text(
                        text = "Fechar",
                        style = MaterialTheme.typography.labelLarge,
                        color = opticalColors.cornerReticle,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CameraBottomDock(
    latestPhoto: PhotoRecord?,
    latestCaptureUri: String?,
    latestCaptureSourceUri: String?,
    lensFacing: CameraLensFacing,
    isReady: Boolean,
    isCapturing: Boolean,
    autoSaveStatus: AutoSaveStatus,
    onOpenLatestCapture: (String) -> Unit,
    onShutterClick: () -> Unit,
    onToggleCameraLens: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val isReducedMotion = rememberIsReducedMotion()

    val flipRotation by animateFloatAsState(
        targetValue = if (lensFacing == CameraLensFacing.FRONT) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "lensFlipRotation",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(opticalColors.viewfinderOverlay)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            )
            .padding(horizontal = spacing.s6, vertical = spacing.s4),
    ) {
        Column(
            modifier = Modifier.align(Alignment.CenterStart),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                modifier = Modifier
                    .size(OpticalDimensions.thumbnailSize)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = if (latestCaptureUri != null) {
                            "Abrir original da última captura para revelar"
                        } else {
                            "Nenhuma fotografia capturada"
                        }
                    }
                    .clickable(
                        enabled = isReady && latestCaptureUri != null,
                        onClick = {
                            (latestCaptureSourceUri ?: latestCaptureUri)?.let(onOpenLatestCapture)
                        },
                    ),
                color = opticalColors.scrimStrong,
                shape = MaterialTheme.shapes.extraSmall,
                border = BorderStroke(
                    width = OpticalDimensions.hairline,
                    color = opticalColors.cornerReticle,
                ),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (latestCaptureUri != null) {
                        AsyncImage(
                            model = latestCaptureUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (latestPhoto != null) {
                        AsyncImage(
                            model = latestPhoto.mediaStoreUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = null,
                            tint = opticalColors.cornerReticle,
                            modifier = Modifier.size(OpticalDimensions.iconMedium),
                        )
                    }
                }
            }
            if (latestCaptureSourceUri != null) {
                Text(
                    text = "Revelar original",
                    style = MaterialTheme.typography.labelSmall,
                    color = opticalColors.cornerReticle,
                )
            }
        }

        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (autoSaveStatus == AutoSaveStatus.SAVING) {
                Text(
                    text = "Salvando",
                    style = MaterialTheme.typography.labelSmall,
                    color = opticalColors.cornerReticle,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }

            ShutterButton(
                onClick = onShutterClick,
                enabled = isReady,
                isCapturing = isCapturing,
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(OpticalDimensions.thumbnailSize)
                .clip(MaterialTheme.shapes.medium)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Alternar câmera. Atual: ${lensFacing.label}"
                }
                .clickable(enabled = isReady, onClick = onToggleCameraLens),
            color = opticalColors.scrimStrong,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(
                width = OpticalDimensions.hairline,
                color = MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cameraswitch,
                    contentDescription = null,
                    tint = opticalColors.cornerReticle,
                    modifier = Modifier
                        .size(OpticalDimensions.iconMedium)
                        .graphicsLayer {
                            rotationZ = if (isReducedMotion) 0f else flipRotation
                        },
                )
            }
        }
    }
}

private fun CameraFlashMode.toCameraXFlashMode(): Int = when (this) {
    CameraFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
    CameraFlashMode.ON -> ImageCapture.FLASH_MODE_ON
    CameraFlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun needsLegacyWritePermission(context: Context): Boolean =
    Build.VERSION.SDK_INT in Build.VERSION_CODES.O..Build.VERSION_CODES.P &&
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) != PackageManager.PERMISSION_GRANTED

private suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    continuation.resume(future.get())
                } catch (error: Throwable) {
                    continuation.resumeWithException(error)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

private fun extractPackedLuma(
    buffer: ByteBuffer,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int,
    out: ByteArray,
) {
    if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) return
    buffer.rewind()
    if (pixelStride == 1 && rowStride == width) {
        val count = minOf(buffer.remaining(), out.size)
        if (count > 0) {
            buffer.get(out, 0, count)
        }
        return
    }

    var dstIndex = 0
    val limit = buffer.limit()
    for (row in 0 until height) {
        val rowStart = row * rowStride
        if (rowStart < 0 || rowStart >= limit || dstIndex >= out.size) break
        if (pixelStride == 1) {
            val available = (limit - rowStart).coerceAtLeast(0)
            val toCopy = minOf(width, available, out.size - dstIndex)
            if (toCopy <= 0) break
            buffer.position(rowStart)
            buffer.get(out, dstIndex, toCopy)
            dstIndex += toCopy
        } else {
            for (col in 0 until width) {
                val srcIndex = rowStart + col * pixelStride
                if (srcIndex < 0 || srcIndex >= limit || dstIndex >= out.size) break
                out[dstIndex++] = buffer.get(srcIndex)
            }
        }
    }
}

private fun extractPackedNv21(
    packedLuma: ByteArray,
    uBuffer: ByteBuffer,
    uRowStride: Int,
    uPixelStride: Int,
    vBuffer: ByteBuffer,
    vRowStride: Int,
    vPixelStride: Int,
    width: Int,
    height: Int,
    out: ByteArray,
) {
    val ySize = width * height
    if (width <= 0 || height <= 0 || ySize <= 0 || out.size < ySize) return
    System.arraycopy(packedLuma, 0, out, 0, minOf(packedLuma.size, ySize))

    if (uRowStride <= 0 || uPixelStride <= 0 || vRowStride <= 0 || vPixelStride <= 0) return
    val chromaWidth = (width + 1) / 2
    val chromaHeight = (height + 1) / 2
    val expectedSize = ySize + chromaWidth * chromaHeight * 2
    if (out.size < expectedSize) return

    uBuffer.rewind()
    vBuffer.rewind()
    val uLimit = uBuffer.limit()
    val vLimit = vBuffer.limit()

    var dstIndex = ySize
    for (row in 0 until chromaHeight) {
        val vRowStart = row * vRowStride
        val uRowStart = row * uRowStride
        for (col in 0 until chromaWidth) {
            if (dstIndex + 1 >= out.size) return
            val vSrcIndex = vRowStart + col * vPixelStride
            val uSrcIndex = uRowStart + col * uPixelStride
            out[dstIndex++] = if (vSrcIndex in 0 until vLimit) {
                vBuffer.get(vSrcIndex)
            } else {
                NEUTRAL_CHROMA_BYTE
            }
            out[dstIndex++] = if (uSrcIndex in 0 until uLimit) {
                uBuffer.get(uSrcIndex)
            } else {
                NEUTRAL_CHROMA_BYTE
            }
        }
    }
}

private const val NEUTRAL_CHROMA_BYTE: Byte = 0x80.toByte()
private const val LIVE_ANALYSIS_WIDTH = 640
private const val LIVE_ANALYSIS_HEIGHT = 480
private const val LIVE_FRAME_INTERVAL_MS = 250L
private const val FOCUS_METERING_DURATION_SEC = 3L
