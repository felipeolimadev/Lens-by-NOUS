package com.nous.camera.feature.roll

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nous.camera.core.designsystem.components.NousEmptyVariant
import com.nous.camera.core.model.RollFilter
import com.nous.camera.core.model.repository.PhotoRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel do Rolo NOUS local respaldado pelo [PhotoRepository].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RollViewModel(
    private val photoRepository: PhotoRepository,
) : ViewModel() {

    private val _selectedFilter = MutableStateFlow(RollFilter.ALL)
    val selectedFilter: StateFlow<RollFilter> = _selectedFilter.asStateFlow()

    private val _selectedPhotoId = MutableStateFlow<Long?>(null)
    val selectedPhotoId: StateFlow<Long?> = _selectedPhotoId.asStateFlow()

    private val historyClearedByUser = MutableStateFlow(false)
    private val retrySignal = MutableStateFlow(0)

    val uiState: StateFlow<RollUiState> = combine(
        _selectedFilter,
        retrySignal,
        historyClearedByUser,
    ) { filter, _, wasCleared ->
        filter to wasCleared
    }.flatMapLatest { (filter, wasCleared) ->
        photoRepository.observePhotos(filter)
            .map { photos ->
                if (photos.isNotEmpty()) {
                    historyClearedByUser.value = false
                    RollUiState.Loaded(photos)
                } else {
                    val emptyVariant = when {
                        filter != RollFilter.ALL -> NousEmptyVariant.FILTER_EMPTY
                        wasCleared -> NousEmptyVariant.HISTORY_CLEARED
                        else -> NousEmptyVariant.FIRST_USE
                    }
                    RollUiState.Empty(emptyVariant)
                }
            }
            .catch { error ->
                emit(
                    RollUiState.Error(
                        message = error.localizedMessage
                            ?: "Nao foi possivel ler o historico local de fotografias.",
                    ),
                )
            }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RollUiState.Loading,
    )

    fun onSelectFilter(filter: RollFilter) {
        _selectedFilter.value = filter
    }

    fun onSelectPhoto(id: Long?) {
        _selectedPhotoId.value = id
    }

    fun onDeletePhoto(id: Long) {
        viewModelScope.launch {
            runCatching {
                photoRepository.deleteById(id)
                if (_selectedPhotoId.value == id) {
                    _selectedPhotoId.value = null
                }
            }
        }
    }

    fun onClearHistory() {
        viewModelScope.launch {
            runCatching {
                photoRepository.clearAll()
                _selectedPhotoId.value = null
                historyClearedByUser.value = true
            }
        }
    }

    fun onRetry() {
        retrySignal.value += 1
    }
}
