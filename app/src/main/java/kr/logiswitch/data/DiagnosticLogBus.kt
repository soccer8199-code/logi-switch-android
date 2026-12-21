package kr.logiswitch.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared thread-safe bus for diagnostic logs, live KeyEvent/MotionEvent monitor,
 * and key-capture mode used by the Button Mapping tab.
 */
object DiagnosticLogBus {
    private const val MAX_LOG_LINES = 400
    private const val MAX_INPUT_EVENTS = 60

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _inputEvents = MutableStateFlow<List<InputEventEntry>>(emptyList())
    val inputEvents: StateFlow<List<InputEventEntry>> = _inputEvents.asStateFlow()

    private val _lastSwitchSummary = MutableStateFlow("아직 호스트 전환 실행 기록이 없습니다.")
    val lastSwitchSummary: StateFlow<String> = _lastSwitchSummary.asStateFlow()

    private val _accessibilityActive = MutableStateFlow(false)
    val accessibilityActive: StateFlow<Boolean> = _accessibilityActive.asStateFlow()

    @Volatile
    var onNextKeyCaptured: ((keyCode: Int, keyName: String) -> Unit)? = null

    fun log(tag: String, message: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val line = "[$ts][$tag] $message"
        synchronized(this) {
            val updated = (_logs.value + line).takeLast(MAX_LOG_LINES)
            _logs.value = updated
        }
    }

    fun clearLogs() {
        synchronized(this) {
            _logs.value = emptyList()
        }
    }

    fun fullLogText(): String = _logs.value.joinToString("\n")

    fun recordInput(kind: String, codeLabel: String, detail: String, deviceName: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val entry = InputEventEntry(ts, kind, codeLabel, detail, deviceName)
        synchronized(this) {
            _inputEvents.value = (listOf(entry) + _inputEvents.value).take(MAX_INPUT_EVENTS)
        }
    }

    fun clearInputEvents() {
        synchronized(this) {
            _inputEvents.value = emptyList()
        }
    }

    fun setLastSwitchSummary(summary: String) {
        _lastSwitchSummary.value = summary
    }

    fun setAccessibilityActive(active: Boolean) {
        _accessibilityActive.value = active
    }
}
