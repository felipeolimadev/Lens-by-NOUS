package com.nous.camera.feature.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.tooling.preview.Preview
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.ThemeMode

@Composable
private fun PreviewViewfinderScene() {
    val bgTop = MaterialTheme.colorScheme.surfaceContainerHigh
    val bgBottom = MaterialTheme.colorScheme.surfaceContainerLowest
    val accentGlow = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
    val reticleTint = MaterialTheme.opticalColors.cornerReticle.copy(alpha = 0.14f)

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(bgTop, bgBottom),
                ),
            ),
    ) {
        drawCircle(
            color = accentGlow,
            radius = size.minDimension * 0.22f,
            center = Offset(size.width * 0.5f, size.height * 0.42f),
        )
        drawCircle(
            color = reticleTint,
            radius = size.minDimension * 0.34f,
            center = Offset(size.width * 0.5f, size.height * 0.42f),
        )
    }
}

private val previewReadyState = CameraUiState.Ready(
    flashMode = CameraFlashMode.AUTO,
    lensFacing = CameraLensFacing.BACK,
    liveSceneHint = LiveSceneHint(
        profile = SceneProfile.BACKLIT_PORTRAIT,
        label = SceneProfile.BACKLIT_PORTRAIT.displayLabel,
        meanLuminance = 0.32f,
        hasFace = true,
        highlightClipRatio = 0.02f,
        faceBoxes = listOf(
            NormalizedRect(
                left = 0.34f,
                top = 0.24f,
                right = 0.66f,
                bottom = 0.56f,
            ),
        ),
    ),
    focusReticle = FocusReticleState(
        normalizedX = 0.5f,
        normalizedY = 0.45f,
        isVisible = true,
    ),
    exposureBiasIndex = 1,
    latestCaptureUri = "content://media/external/images/media/303",
    latestCaptureSourceUri = "file:///data/user/0/com.nous.camera/files/captures/source.jpg",
)

@Preview(name = "Camera Ready - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraReadyDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        CameraScreenContent(
            uiState = previewReadyState,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
            viewfinderContent = { PreviewViewfinderScene() },
        )
    }
}

@Preview(name = "Camera Ready - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraReadyLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        CameraScreenContent(
            uiState = previewReadyState,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
            viewfinderContent = { PreviewViewfinderScene() },
        )
    }
}

@Preview(name = "Camera Permission Priming - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraPermissionPrimingDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        CameraScreenContent(
            uiState = CameraUiState.PermissionPriming,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Permission Priming - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraPermissionPrimingLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        CameraScreenContent(
            uiState = CameraUiState.PermissionPriming,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Permission Denied - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraPermissionDeniedDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        CameraScreenContent(
            uiState = CameraUiState.PermissionDenied,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Permission Denied - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraPermissionDeniedLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        CameraScreenContent(
            uiState = CameraUiState.PermissionDenied,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Hardware Error - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraHardwareErrorDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        CameraScreenContent(
            uiState = CameraUiState.HardwareError(
                message = "A câmera está ocupada por outro aplicativo. Feche o outro aplicativo e tente novamente.",
            ),
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Hardware Error - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraHardwareErrorLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        CameraScreenContent(
            uiState = CameraUiState.HardwareError(
                message = "A câmera está ocupada por outro aplicativo. Feche o outro aplicativo e tente novamente.",
            ),
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Initializing - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraInitializingDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        CameraScreenContent(
            uiState = CameraUiState.Initializing,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}

@Preview(name = "Camera Initializing - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun CameraInitializingLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        CameraScreenContent(
            uiState = CameraUiState.Initializing,
            latestPhoto = null,
            showFramingGrid = true,
            onGrantPermissionClick = {},
            onOpenAppSettingsClick = {},
            onImportFromGalleryClick = {},
            onCycleFlashMode = {},
            onToggleCameraLens = {},
            onOpenRoll = {},
            onOpenSettings = {},
            onTapToFocus = { _, _, _, _ -> },
            onExposureBiasChange = {},
            onDismissCaptureError = {},
            onShutterClick = {},
            onRetryCamera = {},
        )
    }
}
