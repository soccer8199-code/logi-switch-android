package kr.logiswitch.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared thread-safe bus for diagnostic logs, live KeyEvent/MotionEvent monitor,
 * and key-capture mode.
 *
 * Redacts hardware identifiers (MAC addresses, USB device paths) and persists recent logs
 * to cacheDir so traces are never lost across Activity recreation or process restarts.
 */
object DiagnosticLogBus {
    private const val MAX_LOG_LINES = 400
    private const val MAX_PERSISTED_LINES = 160
    private const val MAX_INPUT_EVENTS = 60
    private const val TRACE_FILE_NAME = "diagnostic_trace.txt"

    private val MAC_REGEX = Regex("""(?i)\b([0-9A-F]{2}:){5}[0-9A-F]{2}\b""")
    private val USB_PATH_REGEX = Regex("""/dev/bus/usb/\d+/\d+""")

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var persistenceFile: File? = null

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _inputEvents = MutableStateFlow<List<InputEventEntry>>(emptyList())
    val inputEvents: StateFlow<List<InputEventEntry>> = _inputEvents.asStateFlow()

    private val _lastSwitchSummary = MutableStateFlow("아직 호스트 전환 실행 기록이 없습니다.")
    val lastSwitchSummary: StateFlow<String> = _lastSwitchSummary.asStateFlow()

    private val _lastSwitchTrace = MutableStateFlow<String?>(null)
    val lastSwitchTrace: StateFlow<String?> = _lastSwitchTrace.asStateFlow()

    private val _accessibilityActive = MutableStateFlow(false)
    val accessibilityActive: StateFlow<Boolean> = _accessibilityActive.asStateFlow()

    @Volatile
    var onNextKeyCaptured: ((keyCode: Int, keyName: String) -> Unit)? = null

    fun init(context: Context) {
        synchronized(this) {
            if (persistenceFile != null) return
            val file = File(context.applicationContext.cacheDir, TRACE_FILE_NAME)
            persistenceFile = file
            if (_logs.value.isEmpty() && file.exists()) {
                runCatching {
                    val loaded = file.readLines(Charsets.UTF_8)
                        .filter { it.isNotBlank() }
                        .map { redactIdentifiers(it) }
                        .takeLast(MAX_LOG_LINES)
                    if (loaded.isNotEmpty()) {
                        _logs.value = loaded
                    }
                }
            }
        }
    }

    fun redactIdentifiers(text: String): String {
        return text
            .replace(MAC_REGEX, "[BLE-ID]")
            .replace(USB_PATH_REGEX, "[USB-DEV]")
    }

    fun log(tag: String, message: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val safeMsg = redactIdentifiers(message)
        val line = "[$ts][$tag] $safeMsg"
        synchronized(this) {
            val updated = (_logs.value + line).takeLast(MAX_LOG_LINES)
            _logs.value = updated
            persistLogsLocked(updated)
        }
    }

    fun clearLogs() {
        synchronized(this) {
            _logs.value = emptyList()
            _lastSwitchTrace.value = null
            runCatching { persistenceFile?.delete() }
        }
    }

    fun fullLogText(): String = redactIdentifiers(_logs.value.joinToString("\n"))

    fun recordInput(kind: String, codeLabel: String, detail: String, deviceName: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val entry = InputEventEntry(
            timestamp = ts,
            kind = kind,
            codeLabel = codeLabel,
            detail = redactIdentifiers(detail),
            deviceName = redactIdentifiers(deviceName)
        )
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
        _lastSwitchSummary.value = redactIdentifiers(summary)
    }

    fun setLastSwitchTrace(trace: String?) {
        _lastSwitchTrace.value = trace?.let { redactIdentifiers(it) }
    }

    fun setAccessibilityActive(active: Boolean) {
        _accessibilityActive.value = active
    }

    private fun persistLogsLocked(lines: List<String>) {
        val file = persistenceFile ?: return
        runCatching {
            file.writeText(lines.takeLast(MAX_PERSISTED_LINES).joinToString("\n"), Charsets.UTF_8)
        }
    }
}
