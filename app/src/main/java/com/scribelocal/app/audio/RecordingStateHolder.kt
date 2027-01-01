package com.scribelocal.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class RecordingPhase {
    IDLE,
    RECORDING,
    PAUSED
}

data class LiveTranscriptLine(
    val id: Long,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speakerIndex: Int = -1
)

data class RecordingUiState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val meetingId: String? = null,
    val elapsedMs: Long = 0L,
    val amplitude: Float = 0f,
    val liveStatus: String = "",
    val liveLines: List<LiveTranscriptLine> = emptyList(),
    val livePartialText: String = ""
)

object RecordingStateHolder {
    private val _state = MutableStateFlow(RecordingUiState())
    val state: StateFlow<RecordingUiState> = _state.asStateFlow()

    fun update(newState: RecordingUiState) {
        _state.value = newState
    }

    fun transform(block: (RecordingUiState) -> RecordingUiState) {
        _state.update(block)
    }

    fun reset() {
        _state.value = RecordingUiState()
    }
}
