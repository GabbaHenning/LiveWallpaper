package app.rekorder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class RecStatus { IDLE, RECORDING, PAUSED }

/** Zustand der laufenden Aufnahme. Wird vom Aufnahmedienst geschrieben und von der Oberfläche gelesen. */
object RecordingState {
    private val _status = MutableStateFlow(RecStatus.IDLE)
    val status: StateFlow<RecStatus> = _status.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()

    /** Gesetzt, sobald eine Aufnahme beendet und gespeichert wurde. */
    private val _finished = MutableStateFlow<File?>(null)
    val finished: StateFlow<File?> = _finished.asStateFlow()

    fun begin() {
        _elapsedMs.value = 0L
        _level.value = 0f
        _finished.value = null
        _status.value = RecStatus.RECORDING
    }

    fun setPaused(paused: Boolean) {
        if (_status.value == RecStatus.IDLE) return
        _status.value = if (paused) RecStatus.PAUSED else RecStatus.RECORDING
    }

    fun updateElapsed(ms: Long) {
        _elapsedMs.value = ms
    }

    fun updateLevel(v: Float) {
        _level.value = v
    }

    fun finish(file: File?) {
        _level.value = 0f
        _status.value = RecStatus.IDLE
        _finished.value = file
    }

    fun consumeFinished() {
        _finished.value = null
    }
}
