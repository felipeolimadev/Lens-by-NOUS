package com.nous.camera.feature.roll

import com.nous.camera.core.designsystem.components.NousEmptyVariant
import com.nous.camera.core.model.PhotoRecord

/**
 * Estados da tela do Rolo NOUS cobrindo carregamento, grade populada,
 * tres variantes de vazio e erro recuperavel.
 */
sealed interface RollUiState {
    data object Loading : RollUiState
    data class Loaded(val photos: List<PhotoRecord>) : RollUiState
    data class Empty(val variant: NousEmptyVariant) : RollUiState
    data class Error(val message: String) : RollUiState
}
