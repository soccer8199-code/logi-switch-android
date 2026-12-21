package kr.logiswitch.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared thread-safe bus for diagnostic logs, non-text input monitor,
 * and key-capture mode.
 *
 * - Redacts hardware identifiers (MAC addresses, USB device paths) before storing or exporting.
 * - Persists logs synchronously to filesDir so traces survive crashes and process restarts.
 * - Installs an uncaught exception recorder that captures anonymized crash cause + top app frame.
 */
object DiagnosticLogBus {
    private const val MAX_LOG_LINES = 400
    private const val MAX_PERSISTED_LINES = 200
    private const val MAX_INPUT_EVENTS = 60
    private const val TRACE_FILE_NAME = "logiswitch_trace.log"
    private const val CRASH_FILE_NAME = "logiswitch_last_crash.log"
    private const val VERSION_HEADER_PREFIX = "#VERSION="

    private val MAC_REGEX = Regex("""(?i)\b([0-9A-F]{2}:){5}[0-9A-F]{2}\b""")
    private val USB_PATH_REGEX = Regex("""/dev/bus/usb/\d+/\d+""")

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var storageDir: File? = null

    @Volatile
    private var currentVersionLabel: String = ""

    @Volatile
    private var crashHandlerInstalled = false

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _inputEvents = MutableStateFlow<List<InputEventEntry>>(emptyList())
    val inputEvents: StateFlow<List<InputEventEntry>> = _inputEvents.asStateFlow()

    private val _lastSwitchSummary = MutableStateFlow("아직 호스트 전환 실행 기록이 없습니다.")
    val lastSwitchSummary: StateFlow<String> = _lastSwitchSummary.asStateFlow()

    private val _lastSwitchTrace = MutableStateFlow<String?>(null)
    val lastSwitchTrace: StateFlow<String?> = _lastSwitchTrace.asStateFlow()

    private val _lastCrashSummary = MutableStateFlow<String?>(null)
    val lastCrashSummary: StateFlow<String?> = _lastCrashSummary.asStateFlow()

    private val _lastFollowStatus = MutableStateFlow<String?>(null)
    val lastFollowStatus: StateFlow<String?> = _lastFollowStatus.asStateFlow()

    private val _accessibilityActive = MutableStateFlow(false)
    val accessibilityActive: StateFlow<Boolean> = _accessibilityActive.asStateFlow()

    @Volatile
    var onNextKeyCaptured: ((keyCode: Int, keyName: String) -> Unit)? = null

    fun init(context: Context, appVersionLabel: String = "") {
        initWithDirectory(context.applicationContext.filesDir, appVersionLabel)
    }

    internal fun initWithDirectory(dir: File, appVersionLabel: String = "") {
        synchronized(this) {
            dir.mkdirs()
            storageDir = dir
            if (appVersionLabel.isNotBlank()) {
                currentVersionLabel = appVersionLabel
            }

            val traceFile = File(dir, TRACE_FILE_NAME)
            if (_logs.value.isEmpty() && traceFile.exists()) {
                runCatching {
                    val rawLines = traceFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                    val fileVersion = rawLines.firstOrNull()?.takeIf { it.startsWith(VERSION_HEADER_PREFIX) }
                        ?.removePrefix(VERSION_HEADER_PREFIX)
                    if (appVersionLabel.isNotBlank() && fileVersion != appVersionLabel) {
                        // Archive any headerless (pre-v0.3.5) or older-version routine trace so copied logs stay clean
                        val archive = File(dir, "logiswitch_trace_prev.log")
                        runCatching { traceFile.copyTo(archive, overwrite = true) }
                        traceFile.delete()
                    } else {
                        val loaded = rawLines
                            .filterNot { it.startsWith(VERSION_HEADER_PREFIX) }
                            .map { redactIdentifiers(it) }
                            .takeLast(MAX_LOG_LINES)
                        if (loaded.isNotEmpty()) {
                            _logs.value = loaded
                        }
                    }
                }
            }

            val crashFile = File(dir, CRASH_FILE_NAME)
            if (crashFile.exists()) {
                runCatching {
                    val crashText = redactIdentifiers(crashFile.readText(Charsets.UTF_8).trim())
                    if (crashText.isNotEmpty()) {
                        _lastCrashSummary.value = crashText
                    }
                }
            }
        }
    }

    fun installCrashHandler(context: Context, appVersionLabel: String) {
        val dir = context.applicationContext.filesDir
        initWithDirectory(dir, appVersionLabel)
        synchronized(this) {
            if (crashHandlerInstalled) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                recordCrashToDisk(dir, appVersionLabel, thread.name, throwable)
                previous?.uncaughtException(thread, throwable)
            }
            crashHandlerInstalled = true
        }
    }

    internal fun recordCrashToDisk(
        dir: File,
        appVersionLabel: String,
        threadName: String,
        throwable: Throwable
    ): String {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val appFrame = throwable.stackTrace.firstOrNull { it.className.startsWith("kr.logiswitch") }
            ?: throwable.stackTrace.firstOrNull()
        val frameStr = appFrame?.let { "${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})" } ?: "unknown"
        val safeMsg = redactIdentifiers(throwable.message.orEmpty().take(160))
        val summary = "[$ts][CRASH] $appVersionLabel | thread=$threadName | ${throwable.javaClass.simpleName}: $safeMsg | at $frameStr"

        runCatching {
            dir.mkdirs()
            val crashFile = File(dir, CRASH_FILE_NAME)
            FileOutputStream(crashFile, false).use { fos ->
                fos.write(summary.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            val traceFile = File(dir, TRACE_FILE_NAME)
            FileOutputStream(traceFile, true).use { fos ->
                fos.write(("\n" + summary + "\n").toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
        }
        return summary
    }

    /** Test-only helper to simulate a cold process restart (clears in-memory flows, keeps files on disk). */
    internal fun resetInMemoryForTest() {
        synchronized(this) {
            storageDir = null
            _logs.value = emptyList()
            _inputEvents.value = emptyList()
            _lastSwitchTrace.value = null
            _lastCrashSummary.value = null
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
            _lastCrashSummary.value = null
            storageDir?.let { dir ->
                runCatching { File(dir, TRACE_FILE_NAME).delete() }
                runCatching { File(dir, CRASH_FILE_NAME).delete() }
            }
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

    fun setLastFollowStatus(status: String?) {
        _lastFollowStatus.value = status?.let { redactIdentifiers(it) }
    }

    fun setAccessibilityActive(active: Boolean) {
        _accessibilityActive.value = active
    }

    private fun persistLogsLocked(lines: List<String>) {
        val dir = storageDir ?: return
        runCatching {
            val file = File(dir, TRACE_FILE_NAME)
            val header = if (currentVersionLabel.isNotBlank()) "$VERSION_HEADER_PREFIX$currentVersionLabel\n" else ""
            val content = header + lines.takeLast(MAX_PERSISTED_LINES).joinToString("\n")
            FileOutputStream(file, false).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
        }
    }
}
