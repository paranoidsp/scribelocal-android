package com.scribelocal.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RecordingPhase {
    IDLE,
    RECORDING,
    PAUSED
}

data class RecordingUiState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val meetingId: String? = null,
    val elapsedMs: Long = 0L,
    val amplitude: Float = 0f
)

object RecordingStateHolder {
    private val _state = MutableStateFlow(RecordingUiState())
    val state: StateFlow<RecordingUiState> = _state.asStateFlow()

    fun update(newState: RecordingUiState) {
        _state.value = newState
    }

    fun reset() {
        _state.value = RecordingUiState()
    }
}
