package kr.logiswitch.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class KeyboardReconnectState(val badgeKo: String) {
    DISABLED("꺼짐"),
    CONNECTED("● 연결됨"),
    GRACE_WAIT("◐ 이탈 유예 중"),
    PASSIVE_WAITING("◐ 자동 재연결 대기 중"),
    ACTIVE_CONNECTING("재연결 시도 중..."),
    VERIFYING_HID("BLE 연결됨 · HID 확인 중..."),
    ACL_ONLY_NO_HID("BLE만 연결 · OS HID 미결합"),
    ERROR("재연결 실패 · 재대기")
}

data class KeyboardReconnectStatus(
    val state: KeyboardReconnectState = KeyboardReconnectState.DISABLED,
    val lastResult: String? = null
)

/**
 * Pure, deterministic, JVM-testable state machine for assisting external BLE keyboard
 * (e.g., 한무무 / BT5.0Keyboard) auto-reconnection using ONLY public BLE GATT connect/close primitives.
 *
 * Guarantees:
 * - Completely isolated from Logitech HID++ (HidppLiveButtonManager).
 * - NEVER calls discoverServices(), readDescriptor(), or gatt.disconnect() on the keyboard.
 * - Serializes all GATT operations in a single slot with generation guards so at most 1 BluetoothGatt
 *   handle exists per device and every failure/timeout/disconnect closes its handle (no status 133/62 leaks).
 * - Honest verification: BLE ACL STATE_CONNECTED alone is NOT reported as success until OS HID input
 *   (InputDeviceAdded or HID_HOST_CONNECTED) is confirmed within 4 seconds.
 */
class KeyboardReconnectEngine(
    private val connector: GattConnector,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val gracePeriodMs: Long = DEFAULT_GRACE_PERIOD_MS,
    private val activeTimeoutMs: Long = DEFAULT_ACTIVE_TIMEOUT_MS,
    private val hidVerifyTimeoutMs: Long = DEFAULT_HID_VERIFY_TIMEOUT_MS,
    private val postHidCloseDelayMs: Long = DEFAULT_POST_HID_CLOSE_DELAY_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val logger: (String) -> Unit = { msg -> DiagnosticLogBus.log("KB-RECONNECT", msg) }
) {
    /** Exposes ONLY close() — never disconnect() — so closing an auxiliary handle cannot drop OS HID. */
    interface GattHandle {
        fun close()
    }

    interface GattEventCallback {
        fun onConnected()
        fun onDisconnected(status: Int)
    }

    interface GattConnector {
        fun connect(address: String, autoConnect: Boolean, callback: GattEventCallback): GattHandle?
    }

    private enum class SlotMode {
        NONE,
        PASSIVE_AUTO,
        ACTIVE_FAST,
        CONNECTED_AWAITING_HID,
        CONNECTED_HID_CONFIRMED
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()

    private var activeHandle: GattHandle? = null
    private var activeMode: SlotMode = SlotMode.NONE
    private var activeAddress: String? = null
    private var activeName: String = "BT키보드"
    private var generation: Long = 0L
    private var scheduledJob: Job? = null
    private var hidConnected: Boolean = false

    private val _status = MutableStateFlow(KeyboardReconnectStatus())
    val status: StateFlow<KeyboardReconnectStatus> = _status.asStateFlow()

    fun isHandleOpen(): Boolean = synchronized(lock) { activeHandle != null }

    fun syncState(
        enabled: Boolean,
        address: String?,
        name: String?,
        isHidConnectedNow: Boolean
    ) {
        synchronized(lock) {
            hidConnected = isHidConnectedNow
            if (!enabled) {
                cancelAndCloseLocked()
                updateStatusLocked(KeyboardReconnectState.DISABLED, keepLastResult = true)
                return
            }
            if (!isEligibleKeyboardTarget(address, name)) {
                cancelAndCloseLocked()
                updateStatusLocked(KeyboardReconnectState.DISABLED, "대상 외부 BLE 키보드가 선택되지 않았습니다")
                return
            }
            val safeAddr = address!!.trim().uppercase()
            val safeName = name!!.trim()
            if (isHidConnectedNow) {
                if (activeMode == SlotMode.CONNECTED_AWAITING_HID) {
                    handleHidConfirmedLocked(safeName)
                } else {
                    cancelAndCloseLocked()
                    updateStatusLocked(KeyboardReconnectState.CONNECTED, keepLastResult = true)
                }
                return
            }
            // Keyboard is currently disconnected and feature is enabled.
            // If already waiting (passive/grace) or actively connecting/verifying for the SAME target, keep it.
            if (activeAddress == safeAddr && (
                    activeMode == SlotMode.PASSIVE_AUTO ||
                        activeMode == SlotMode.ACTIVE_FAST ||
                        activeMode == SlotMode.CONNECTED_AWAITING_HID ||
                        _status.value.state == KeyboardReconnectState.GRACE_WAIT
                    )
            ) {
                return
            }
            startPassiveAutoConnectLocked(safeAddr, safeName, reason = "초기 대기 등록")
        }
    }

    /**
     * Called when the watched external keyboard actually departed from an active HID input state.
     * Waits [gracePeriodMs] (3.5s) before registering passive autoConnect=true so switching away
     * with Fn+PgDn does not immediately yank the keyboard back.
     */
    fun onKeyboardDeparted(
        enabled: Boolean,
        address: String?,
        name: String?
    ) {
        synchronized(lock) {
            hidConnected = false
            cancelAndCloseLocked()
            if (!enabled || !isEligibleKeyboardTarget(address, name)) {
                if (!enabled) {
                    updateStatusLocked(KeyboardReconnectState.DISABLED, keepLastResult = true)
                }
                return
            }
            val safeAddr = address!!.trim().uppercase()
            val safeName = name!!.trim()
            activeAddress = safeAddr
            activeName = safeName
            val myGen = ++generation
            updateStatusLocked(KeyboardReconnectState.GRACE_WAIT, keepLastResult = true)
            logger("$safeName 이탈 감지 — ${gracePeriodMs}ms 유예 후 자동 재연결 대기(autoConnect=true) 등록 예정")
            scheduledJob = scope.launch {
                delay(gracePeriodMs)
                synchronized(lock) {
                    if (generation != myGen || hidConnected) return@launch
                    startPassiveAutoConnectLocked(safeAddr, safeName, reason = "이탈 유예 완료")
                }
            }
        }
    }

    /**
     * Called when OS confirms the watched keyboard is active as a real HID input device
     * (InputDeviceAdded or HID_HOST_CONNECTED).
     */
    fun onKeyboardHidConfirmed(name: String? = null) {
        synchronized(lock) {
            hidConnected = true
            val safeName = name?.takeIf { it.isNotBlank() } ?: activeName
            if (activeMode == SlotMode.CONNECTED_AWAITING_HID) {
                handleHidConfirmedLocked(safeName)
            } else {
                val hadPendingHandle = activeHandle != null
                scheduledJob?.cancel()
                scheduledJob = null
                if (hadPendingHandle) {
                    // Passive autoConnect handle was open while OS connected HID natively;
                    // close only after brief delay without calling disconnect().
                    activeMode = SlotMode.CONNECTED_HID_CONFIRMED
                    val myGen = ++generation
                    logger("$safeName HID 입력 활성화 확인 — 보조 GATT 슬롯 정리 예약(${postHidCloseDelayMs}ms)")
                    updateStatusLocked(KeyboardReconnectState.CONNECTED, "${timeTag()} $safeName HID 연결 확인됨")
                    scheduledJob = scope.launch {
                        delay(postHidCloseDelayMs)
                        synchronized(lock) {
                            if (generation != myGen) return@launch
                            closeHandleOnlyLocked()
                        }
                    }
                } else {
                    generation++
                    activeMode = SlotMode.NONE
                    updateStatusLocked(KeyboardReconnectState.CONNECTED, keepLastResult = true)
                }
            }
        }
    }

    /**
     * Called when the Logitech mouse (e.g., MX Master 4) returns to this tablet.
     * If the watched keyboard is still disconnected, upgrades from slow passive autoConnect=true
     * to a 4-second active connectGatt(autoConnect=false, TRANSPORT_LE) attempt.
     */
    fun onLogitechMouseReturned(
        enabled: Boolean,
        address: String?,
        name: String?,
        isHidConnectedNow: Boolean
    ) {
        synchronized(lock) {
            hidConnected = isHidConnectedNow
            if (!enabled || isHidConnectedNow || !isEligibleKeyboardTarget(address, name)) return
            if (activeMode == SlotMode.ACTIVE_FAST || activeMode == SlotMode.CONNECTED_AWAITING_HID) {
                return
            }
            startActiveConnectLocked(address!!.trim().uppercase(), name!!.trim(), triggerReason = "마우스 복귀")
        }
    }

    /**
     * Manual 1-tap reconnect attempt triggered from UI ("지금 재연결 시도").
     */
    fun triggerManualReconnectNow(
        address: String?,
        name: String?,
        isHidConnectedNow: Boolean
    ): Pair<Boolean, String> {
        synchronized(lock) {
            hidConnected = isHidConnectedNow
            if (isHidConnectedNow) {
                updateStatusLocked(KeyboardReconnectState.CONNECTED, "${timeTag()} 이미 HID 입력으로 연결됨")
                return true to "이미 키보드가 연결되어 있습니다"
            }
            if (!isEligibleKeyboardTarget(address, name)) {
                return false to "먼저 따라가기 대상에서 외부 BLE 키보드(예: BT5.0Keyboard)를 선택해 주세요"
            }
            val safeAddr = address!!.trim().uppercase()
            val safeName = name!!.trim()
            startActiveConnectLocked(safeAddr, safeName, triggerReason = "수동 1탭")
            return true to "$safeName 능동 재연결 시도 중..."
        }
    }

    fun onBluetoothTurnedOn(
        enabled: Boolean,
        address: String?,
        name: String?,
        isHidConnectedNow: Boolean
    ) {
        synchronized(lock) {
            hidConnected = isHidConnectedNow
            cancelAndCloseLocked()
            if (!enabled || !isEligibleKeyboardTarget(address, name)) return
            if (isHidConnectedNow) {
                updateStatusLocked(KeyboardReconnectState.CONNECTED, keepLastResult = true)
                return
            }
            startPassiveAutoConnectLocked(address!!.trim().uppercase(), name!!.trim(), reason = "Bluetooth ON 자동 재등록")
        }
    }

    fun onBluetoothTurnedOff() {
        synchronized(lock) {
            hidConnected = false
            cancelAndCloseLocked()
            logger("Bluetooth 꺼짐 감지 — 보조 GATT 핸들 정리")
        }
    }

    fun stop() {
        synchronized(lock) {
            cancelAndCloseLocked()
            updateStatusLocked(KeyboardReconnectState.DISABLED, keepLastResult = true)
        }
    }

    private fun handleHidConfirmedLocked(safeName: String) {
        scheduledJob?.cancel()
        scheduledJob = null
        activeMode = SlotMode.CONNECTED_HID_CONFIRMED
        val myGen = ++generation
        val msg = "$safeName HID 입력 활성화 확인! (자동 재연결 성공)"
        logger(msg)
        updateStatusLocked(KeyboardReconnectState.CONNECTED, "${timeTag()} 자동 재연결 성공 (HID 입력 확인)")
        scheduledJob = scope.launch {
            delay(postHidCloseDelayMs)
            synchronized(lock) {
                if (generation != myGen) return@launch
                closeHandleOnlyLocked()
                logger("$safeName 보조 GATT 슬롯 안전 회수 완료 (close only)")
            }
        }
    }

    private fun startPassiveAutoConnectLocked(address: String, name: String, reason: String) {
        cancelAndCloseLocked()
        activeAddress = address
        activeName = name
        val myGen = ++generation
        val callback = createCallback(myGen, address, name, isActiveAttempt = false)
        val handle = connector.connect(address, true, callback)
        if (handle == null) {
            logger("$name autoConnect=true 등록 실패 ($reason) — 권한 또는 어댑터 상태 확인 필요")
            updateStatusLocked(KeyboardReconnectState.ERROR, "${timeTag()} 대기 등록 실패(권한/BT 상태)")
            return
        }
        activeHandle = handle
        activeMode = SlotMode.PASSIVE_AUTO
        logger("$name 자동 재연결 대기 등록 (autoConnect=true, TRANSPORT_LE · $reason)")
        updateStatusLocked(KeyboardReconnectState.PASSIVE_WAITING, keepLastResult = true)
    }

    private fun startActiveConnectLocked(address: String, name: String, triggerReason: String) {
        cancelAndCloseLocked()
        activeAddress = address
        activeName = name
        val myGen = ++generation
        logger("$name 능동 빠른 재연결 시도 ($triggerReason · autoConnect=false, 최대 ${activeTimeoutMs}ms)")
        updateStatusLocked(KeyboardReconnectState.ACTIVE_CONNECTING, keepLastResult = true)

        val callback = createCallback(myGen, address, name, isActiveAttempt = true)
        val handle = connector.connect(address, false, callback)
        if (handle == null) {
            logger("$name 능동 재연결 호출 실패 — autoConnect=true 대기로 복귀")
            updateStatusLocked(KeyboardReconnectState.ERROR, "${timeTag()} 능동 재연결 시작 실패")
            startPassiveAutoConnectLocked(address, name, reason = "능동 시작 실패 후 복귀")
            return
        }
        activeHandle = handle
        activeMode = SlotMode.ACTIVE_FAST

        scheduledJob = scope.launch {
            delay(activeTimeoutMs)
            synchronized(lock) {
                if (generation != myGen || activeMode != SlotMode.ACTIVE_FAST) return@launch
                logger("$name 능동 재연결 ${activeTimeoutMs}ms 타임아웃 — 핸들 정리 후 autoConnect=true 대기로 복귀")
                updateStatusLocked(
                    KeyboardReconnectState.PASSIVE_WAITING,
                    "${timeTag()} 능동 재연결 응답 없음(${activeTimeoutMs}ms) · 대기 복귀"
                )
                startPassiveAutoConnectLocked(address, name, reason = "능동 타임아웃 후 복귀")
            }
        }
    }

    private fun createCallback(
        myGen: Long,
        address: String,
        name: String,
        isActiveAttempt: Boolean
    ): GattEventCallback = object : GattEventCallback {
        override fun onConnected() {
            synchronized(lock) {
                if (generation != myGen) return
                scheduledJob?.cancel()
                scheduledJob = null
                if (hidConnected) {
                    handleHidConfirmedLocked(name)
                    return
                }
                activeMode = SlotMode.CONNECTED_AWAITING_HID
                logger("$name BLE ACL 연결됨 — OS HID 입력 결합 확인 중(최대 ${hidVerifyTimeoutMs / 1000}초)")
                updateStatusLocked(KeyboardReconnectState.VERIFYING_HID, keepLastResult = true)

                scheduledJob = scope.launch {
                    delay(hidVerifyTimeoutMs)
                    synchronized(lock) {
                        if (generation != myGen || activeMode != SlotMode.CONNECTED_AWAITING_HID) return@launch
                        logger("BLE ACL 링크는 열렸으나 OS HID 입력 프로필 미결합 (삼성 One UI 정책 제한 가능성)")
                        updateStatusLocked(
                            KeyboardReconnectState.ACL_ONLY_NO_HID,
                            "${timeTag()} BLE ACL 연결됨 · OS HID 미결합 (One UI 제한 가능)"
                        )
                        closeHandleOnlyLocked()
                    }
                }
            }
        }

        override fun onDisconnected(status: Int) {
            synchronized(lock) {
                if (generation != myGen) return
                scheduledJob?.cancel()
                scheduledJob = null
                val prevMode = activeMode
                closeHandleOnlyLocked()

                if (hidConnected) {
                    updateStatusLocked(KeyboardReconnectState.CONNECTED, keepLastResult = true)
                    return
                }

                logger("$name GATT 연결 종료/실패 (status=$status, mode=$prevMode) — 핸들 close() 완료")
                if (isActiveAttempt && prevMode == SlotMode.ACTIVE_FAST) {
                    updateStatusLocked(
                        KeyboardReconnectState.PASSIVE_WAITING,
                        "${timeTag()} 능동 시도 실패(status=$status) · 대기 복귀"
                    )
                    startPassiveAutoConnectLocked(address, name, reason = "능동 실패(status=$status) 후 복귀")
                } else {
                    updateStatusLocked(
                        KeyboardReconnectState.ERROR,
                        "${timeTag()} GATT 종료(status=$status)"
                    )
                }
            }
        }
    }

    private fun cancelAndCloseLocked() {
        generation++
        scheduledJob?.cancel()
        scheduledJob = null
        closeHandleOnlyLocked()
    }

    private fun closeHandleOnlyLocked() {
        val handle = activeHandle
        activeHandle = null
        activeMode = SlotMode.NONE
        if (handle != null) {
            runCatching { handle.close() }
        }
    }

    private fun updateStatusLocked(
        newState: KeyboardReconnectState,
        newResult: String? = null,
        keepLastResult: Boolean = false
    ) {
        val result = when {
            newResult != null -> newResult
            keepLastResult -> _status.value.lastResult
            else -> null
        }
        _status.value = KeyboardReconnectStatus(state = newState, lastResult = result)
    }

    private fun timeTag(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(clockMs()))

    companion object {
        const val DEFAULT_GRACE_PERIOD_MS = 3_500L
        const val DEFAULT_ACTIVE_TIMEOUT_MS = 4_000L
        const val DEFAULT_HID_VERIFY_TIMEOUT_MS = 4_000L
        const val DEFAULT_POST_HID_CLOSE_DELAY_MS = 500L

        /**
         * Strictly allows only an external non-Logitech, non-cover BLE keyboard (e.g., BT5.0Keyboard).
         */
        fun isEligibleKeyboardTarget(address: String?, name: String?): Boolean {
            if (address.isNullOrBlank()) return false
            val trimmedName = name?.trim().orEmpty()
            if (trimmedName.isEmpty() || trimmedName == "선택된 키보드 없음") return false
            if (DeviceDiscoveryManager.isCoverOrTouchpadName(trimmedName)) return false
            if (DeviceDiscoveryManager.isLogitechDeviceName(trimmedName)) return false
            return true
        }
    }
}

/**
 * Android singleton wiring [KeyboardReconnectEngine] to public BluetoothDevice.connectGatt(..., TRANSPORT_LE).
 *
 * Strictly isolated from [HidppLiveButtonManager] and never calls discoverServices() or readDescriptor().
 */
object KeyboardReconnectHelper {

    @Volatile
    private var appContext: Context? = null

    private val engine: KeyboardReconnectEngine by lazy {
        KeyboardReconnectEngine(
            connector = object : KeyboardReconnectEngine.GattConnector {
                @SuppressLint("MissingPermission")
                override fun connect(
                    address: String,
                    autoConnect: Boolean,
                    callback: KeyboardReconnectEngine.GattEventCallback
                ): KeyboardReconnectEngine.GattHandle? {
                    val ctx = appContext ?: return null
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                    ) {
                        DiagnosticLogBus.log("KB-RECONNECT", "BLUETOOTH_CONNECT 권한 없음 — 재연결 보조 생략")
                        return null
                    }
                    val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return null
                    val adapter = manager.adapter ?: return null
                    if (!adapter.isEnabled) {
                        DiagnosticLogBus.log("KB-RECONNECT", "Bluetooth 어댑터 꺼짐 — 재연결 보조 생략")
                        return null
                    }
                    val device = try {
                        adapter.getRemoteDevice(address)
                    } catch (e: Throwable) {
                        DiagnosticLogBus.log("KB-RECONNECT", "대상 BLE 기기 조회 실패(${e.javaClass.simpleName}): ${e.message}")
                        return null
                    }
                    val gattCallback = object : BluetoothGattCallback() {
                        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                            when {
                                status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED ->
                                    callback.onConnected()
                                newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS ->
                                    callback.onDisconnected(status)
                            }
                        }
                    }
                    val gatt = try {
                        device.connectGatt(ctx, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
                    } catch (e: SecurityException) {
                        DiagnosticLogBus.log("KB-RECONNECT", "connectGatt 권한 예외: ${e.message}")
                        return null
                    } catch (e: Throwable) {
                        DiagnosticLogBus.log("KB-RECONNECT", "connectGatt 예외(${e.javaClass.simpleName}): ${e.message}")
                        return null
                    } ?: return null

                    return object : KeyboardReconnectEngine.GattHandle {
                        override fun close() {
                            runCatching { gatt.close() }
                        }
                    }
                }
            }
        )
    }

    val status: StateFlow<KeyboardReconnectStatus>
        get() = engine.status

    fun syncFromPreferences(context: Context, isWatchedKeyboardHidConnected: Boolean) {
        val app = context.applicationContext
        appContext = app
        val prefs = AppPreferences(app)
        val enabled = prefs.keyboardAutoReconnectEnabled
        val (addr, name) = resolveTarget(app, prefs)
        engine.syncState(
            enabled = enabled,
            address = addr,
            name = name,
            isHidConnectedNow = isWatchedKeyboardHidConnected
        )
    }

    fun onKeyboardDeparted(context: Context, eventAddress: String?, eventName: String?) {
        val app = context.applicationContext
        appContext = app
        val prefs = AppPreferences(app)
        val (addr, name) = resolveTarget(app, prefs, fallbackAddress = eventAddress, fallbackName = eventName)
        engine.onKeyboardDeparted(
            enabled = prefs.keyboardAutoReconnectEnabled,
            address = addr,
            name = name
        )
    }

    fun onKeyboardHidConfirmed(context: Context, eventName: String?) {
        appContext = context.applicationContext
        engine.onKeyboardHidConfirmed(eventName)
    }

    fun onLogitechMouseReturned(context: Context, mouseName: String?, isWatchedKeyboardHidConnected: Boolean) {
        if (!DeviceDiscoveryManager.isLogitechDeviceName(mouseName)) return
        val app = context.applicationContext
        appContext = app
        val prefs = AppPreferences(app)
        if (!prefs.keyboardAutoReconnectEnabled) return
        val (addr, name) = resolveTarget(app, prefs)
        engine.onLogitechMouseReturned(
            enabled = true,
            address = addr,
            name = name,
            isHidConnectedNow = isWatchedKeyboardHidConnected
        )
    }

    fun triggerManualReconnectNow(context: Context, isWatchedKeyboardHidConnected: Boolean): Pair<Boolean, String> {
        val app = context.applicationContext
        appContext = app
        val prefs = AppPreferences(app)
        val (addr, name) = resolveTarget(app, prefs)
        return engine.triggerManualReconnectNow(
            address = addr,
            name = name,
            isHidConnectedNow = isWatchedKeyboardHidConnected
        )
    }

    fun onBluetoothTurnedOn(context: Context, isWatchedKeyboardHidConnected: Boolean = false) {
        val app = context.applicationContext
        appContext = app
        val prefs = AppPreferences(app)
        val (addr, name) = resolveTarget(app, prefs)
        engine.onBluetoothTurnedOn(
            enabled = prefs.keyboardAutoReconnectEnabled,
            address = addr,
            name = name,
            isHidConnectedNow = isWatchedKeyboardHidConnected
        )
    }

    fun onBluetoothTurnedOff() {
        engine.onBluetoothTurnedOff()
    }

    fun stop() {
        engine.stop()
    }

    @SuppressLint("MissingPermission")
    private fun resolveTarget(
        context: Context,
        prefs: AppPreferences,
        fallbackAddress: String? = null,
        fallbackName: String? = null
    ): Pair<String?, String?> {
        val savedAddr = prefs.followKeyboardAddress?.trim()?.takeIf { it.isNotEmpty() }
        val savedName = prefs.followKeyboardName.trim().takeIf { it.isNotEmpty() && it != "선택된 키보드 없음" }
        val chosenName = savedName ?: fallbackName?.trim()
        if (savedAddr != null && KeyboardReconnectEngine.isEligibleKeyboardTarget(savedAddr, chosenName)) {
            return savedAddr to chosenName
        }
        val fbAddr = fallbackAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (fbAddr != null && KeyboardReconnectEngine.isEligibleKeyboardTarget(fbAddr, chosenName)) {
            return fbAddr to chosenName
        }
        // Safe fallback: if user selected a keyboard name without stored MAC, find first bonded match
        if (chosenName != null && !DeviceDiscoveryManager.isCoverOrTouchpadName(chosenName) && !DeviceDiscoveryManager.isLogitechDeviceName(chosenName)) {
            val matchedBonded = runCatching {
                val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                manager?.adapter?.bondedDevices?.firstOrNull { dev ->
                    dev.name?.trim().equals(chosenName, ignoreCase = true)
                }?.address
            }.getOrNull()
            if (!matchedBonded.isNullOrBlank()) {
                return matchedBonded to chosenName
            }
        }
        return null to chosenName
    }
}
