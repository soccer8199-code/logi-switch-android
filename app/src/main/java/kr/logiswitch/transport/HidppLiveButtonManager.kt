package kr.logiswitch.transport

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.engine.HidppCommands
import kr.logiswitch.engine.HidppFeatureId
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HostSwitchOutcome
import kr.logiswitch.engine.ReprogControlInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure, testable controller for HID++ 0x1B04 button diversion, safety guards (never divert 0x0050/0x0051),
 * temporary capture-mode restore, dynamic divert/undivert sync, and edge-triggered button event routing.
 */
class HidppButtonEventProcessor(
    private val getMappedAction: (cid: Int) -> MappedAction,
    private val setDivert: (cid: Int, divert: Boolean) -> Result<Unit>,
    private val onSwitchHost: (hostIndex: Int) -> Unit,
    private val onCycleHost: () -> Unit,
    private val onSystemAction: (MappedAction) -> Boolean = { false },
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lastPressedCids = HashSet<Int>()
    private val activeMappedDiverts = HashSet<Int>()
    private val tempDivertedForCapture = HashSet<Int>()
    private val lastActionTimestampMs = AtomicLong(0L)

    @Volatile
    var captureCallback: ((cid: Int) -> Unit)? = null

    fun getActiveDivertedCids(): Set<Int> = activeMappedDiverts.toSet()

    /**
     * Synchronizes 0x1B04 diverts with current user mappings:
     * - Enables divert (flags=0x03) for newly mapped divertable non-primary buttons.
     * - Skips already-active diverts unless [forceReapply] is true (e.g., after 0x1D4B reconnect).
     * - Disables divert (flags=0x02) for previously diverted buttons now set to NONE.
     */
    fun applyMappedDiverts(controls: List<ReprogControlInfo>, forceReapply: Boolean = false): List<Int> {
        val desired = LinkedHashSet<Int>()
        for (c in controls) {
            if (!c.isDivertable || c.isProtectedPrimaryClick) continue
            if (getMappedAction(c.cid) != MappedAction.NONE) {
                desired += c.cid
            }
        }

        // Un-divert buttons that are no longer mapped
        val toRemove = activeMappedDiverts.filter { !desired.contains(it) }
        for (cid in toRemove) {
            if (!ReprogControlInfo.isProtectedPrimaryClick(cid)) {
                setDivert(cid, false)
            }
            activeMappedDiverts.remove(cid)
        }

        // Divert desired mapped buttons (skip already-diverted CIDs to avoid redundant BLE writes)
        val newlyDiverted = mutableListOf<Int>()
        for (cid in desired) {
            if (!forceReapply && activeMappedDiverts.contains(cid)) {
                continue
            }
            if (setDivert(cid, true).isSuccess) {
                activeMappedDiverts += cid
                newlyDiverted += cid
            }
        }
        return newlyDiverted
    }

    /**
     * Temporarily diverts all non-primary divertable buttons for auto-detect capture.
     * NEVER diverts 0x0050 (Left Click) or 0x0051 (Right Click).
     */
    fun beginCapture(controls: List<ReprogControlInfo>, onCaptured: (cid: Int) -> Unit): List<Int> {
        captureCallback = onCaptured
        tempDivertedForCapture.clear()
        val newlyDiverted = mutableListOf<Int>()
        for (c in controls) {
            if (!c.isDivertable || c.isProtectedPrimaryClick) continue
            if (getMappedAction(c.cid) == MappedAction.NONE) {
                if (setDivert(c.cid, true).isSuccess) {
                    tempDivertedForCapture += c.cid
                    newlyDiverted += c.cid
                }
            }
        }
        return newlyDiverted
    }

    /**
     * Restores divert=false for every button that was temporarily diverted for capture
     * and still has no user-saved mapping.
     */
    fun endCaptureAndRestore(): List<Int> {
        captureCallback = null
        val restored = mutableListOf<Int>()
        val snapshot = tempDivertedForCapture.toList()
        tempDivertedForCapture.clear()
        for (cid in snapshot) {
            if (ReprogControlInfo.isProtectedPrimaryClick(cid)) continue
            if (getMappedAction(cid) == MappedAction.NONE) {
                if (setDivert(cid, false).isSuccess) {
                    restored += cid
                }
            }
        }
        return restored
    }

    /**
     * Processes a decoded 0x1B04 event 0 (divertedButtonsEvent) packet.
     * Rising-edge triggered (fires once per press, resets on 0x0000 release) with 450ms debounce.
     */
    fun onDivertedButtonsEvent(packet: HidppPacket): Int? {
        val currentPressed = HidppCommands.parseDivertedButtonsEvent(packet)
        val newlyPressed = currentPressed.filter { !lastPressedCids.contains(it) }
        lastPressedCids.clear()
        lastPressedCids.addAll(currentPressed)

        val firstNew = newlyPressed.firstOrNull() ?: return null
        if (ReprogControlInfo.isProtectedPrimaryClick(firstNew)) return null

        val cb = captureCallback
        if (cb != null) {
            captureCallback = null
            cb(firstNew)
            endCaptureAndRestore()
            return firstNew
        }

        val action = getMappedAction(firstNew)
        if (action == MappedAction.NONE) return null

        val now = clockMs()
        val prev = lastActionTimestampMs.get()
        if (now - prev < 450L) return null
        lastActionTimestampMs.set(now)

        DiagnosticLogBus.recordInput(
            kind = "HID++",
            codeLabel = "CID 0x%04X".format(firstNew),
            detail = "0x1B04 diverted → ${action.labelKo}",
            deviceName = "Logitech Mouse"
        )
        DiagnosticLogBus.log("HID++-BTN", "버튼 눌림 감지(CID=0x%04X) → 매핑(${action.labelKo}) 실행".format(firstNew))

        when (action) {
            MappedAction.SWITCH_HOST_1 -> onSwitchHost(0)
            MappedAction.SWITCH_HOST_2 -> onSwitchHost(1)
            MappedAction.SWITCH_HOST_3 -> onSwitchHost(2)
            MappedAction.CYCLE_NEXT_HOST -> onCycleHost()
            MappedAction.SYSTEM_BACK,
            MappedAction.SYSTEM_HOME,
            MappedAction.SYSTEM_RECENTS,
            MappedAction.SYSTEM_SPLIT_SCREEN,
            MappedAction.SYSTEM_NOTIFICATIONS -> {
                val ok = runCatching { onSystemAction(action) }.getOrDefault(false)
                DiagnosticLogBus.log("HID++-BTN", "시스템 동작(${action.labelKo}) 결과: ${if (ok) "성공" else "실패(접근성 확인 필요)"}")
            }
            MappedAction.NONE -> Unit
        }
        return firstNew
    }
}

/**
 * Singleton manager that maintains a live BLE Vendor HID++ (00010001, 18B) session for:
 * - Dynamic 0x1B04 CID enumeration (including MX Master 4 top Gesture & Actions Ring buttons)
 * - Auto-detect temporary divert & guaranteed restore
 * - Always-on background HID++ button remapping & instant 0x1814 host switching on the SAME GATT session
 * - Automatic divert re-application on reconnect / 0x1D4B Wireless Device Status broadcast
 */
object HidppLiveButtonManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    @Volatile
    private var activeTransport: BleHidppTransport? = null

    @Volatile
    private var activeSession: HidppSession? = null

    @Volatile
    private var activeAddress: String? = null

    @Volatile
    private var reprogFeatureIndex: Int = 0

    @Volatile
    private var wirelessStatusFeatureIndex: Int = 0

    @Volatile
    private var liveHostCount: Int = 3

    @Volatile
    private var liveCurrentHostIndex: Int? = null

    @Volatile
    private var processor: HidppButtonEventProcessor? = null

    private const val PEER_USER_SUPPRESS_MS = 12_000L

    @Volatile
    private var suppressAutoReconnectUntilMs: Long = 0L

    @Volatile
    var systemActionHandler: ((MappedAction) -> Boolean)? = null

    private val _discoveredControls = MutableStateFlow<List<ReprogControlInfo>>(emptyList())
    val discoveredControls: StateFlow<List<ReprogControlInfo>> = _discoveredControls.asStateFlow()

    private val _activeDivertedCids = MutableStateFlow<Set<Int>>(emptySet())
    val activeDivertedCids: StateFlow<Set<Int>> = _activeDivertedCids.asStateFlow()

    private val _liveConnected = MutableStateFlow(false)
    val liveConnected: StateFlow<Boolean> = _liveConnected.asStateFlow()

    private val _verifiedCapability = MutableStateFlow(kr.logiswitch.data.HidppControlCapability.UNKNOWN)
    val verifiedCapability: StateFlow<kr.logiswitch.data.HidppControlCapability> = _verifiedCapability.asStateFlow()

    private val _verifiedProtocolVersion = MutableStateFlow<String?>(null)
    val verifiedProtocolVersion: StateFlow<String?> = _verifiedProtocolVersion.asStateFlow()

    private val _currentHostIndex = MutableStateFlow<Int?>(null)
    val currentHostIndex: StateFlow<Int?> = _currentHostIndex.asStateFlow()

    private val _hostCount = MutableStateFlow(3)
    val hostCount: StateFlow<Int> = _hostCount.asStateFlow()

    /** Shared debounce timestamp so Accessibility KeyEvent & HID++ 0x1B04 don't double-fire. */
    val lastHidppTriggerMs = AtomicLong(0L)

    /** Pure testable filter: ONLY Logitech devices may open a live HID++ GATT session. */
    internal fun shouldAllowLiveGattConnect(deviceName: String?): Boolean {
        return DeviceDiscoveryManager.isLogitechDeviceName(deviceName)
    }

    /** Pure testable reconnect suppression check after status=19 (PEER_USER) or intentional CHANGE_HOST. */
    internal fun isReconnectSuppressed(nowMs: Long, explicitReturnEvent: Boolean): Boolean {
        if (explicitReturnEvent) return false
        return nowMs < suppressAutoReconnectUntilMs
    }

    internal fun markIntentionalHostSwitchAway(nowMs: Long = System.currentTimeMillis()) {
        suppressAutoReconnectUntilMs = nowMs + PEER_USER_SUPPRESS_MS
    }

    internal fun clearReconnectSuppression() {
        suppressAutoReconnectUntilMs = 0L
    }

    internal fun updateVerifiedStateForTest(
        capability: kr.logiswitch.data.HidppControlCapability,
        protocolVersion: String?,
        hostIdx: Int?,
        totalHosts: Int
    ) {
        _verifiedCapability.value = capability
        _verifiedProtocolVersion.value = protocolVersion
        _currentHostIndex.value = hostIdx
        _hostCount.value = totalHosts.coerceIn(1, 3)
        liveCurrentHostIndex = hostIdx
        liveHostCount = totalHosts.coerceIn(1, 3)
    }

    /**
     * Called when a Logitech device explicitly returns (ACL_CONNECTED / HID_HOST_CONNECTED / InputDeviceAdded).
     * Clears post-switch suppression and reconnects immediately.
     */
    fun onLogitechDeviceReturned(context: Context, bleAddress: String?, deviceName: String?) {
        if (!shouldAllowLiveGattConnect(deviceName)) return
        clearReconnectSuppression()
        syncIfNeeded(context, bleAddress, deviceName = deviceName, forceConnect = false, explicitReturnEvent = true)
    }

    /**
     * Bridges any legacy preset keyCode mappings to CIDs and ensures the live 00010001 BLE listener
     * is connected and diverting mapped CIDs whenever remapEnabled == true.
     * Strictly rejects non-Logitech devices (e.g., BT5.0Keyboard, LE Audio).
     */
    fun syncIfNeeded(
        context: Context,
        bleAddress: String?,
        deviceName: String? = null,
        forceConnect: Boolean = false,
        explicitReturnEvent: Boolean = false
    ) {
        val prefs = AppPreferences(context)
        val bridged = prefs.bridgeLegacyKeyMappingsToCids()
        if (bridged > 0) {
            DiagnosticLogBus.log("HID++-BTN", "기존 키 매핑 ${bridged}건을 HID++ CID 매핑으로 자동 연동했습니다.")
        }
        if (bleAddress.isNullOrBlank()) return
        if (deviceName != null && !shouldAllowLiveGattConnect(deviceName)) {
            // Never open GATT to BT5.0Keyboard, earbuds, or unnamed LE Audio devices!
            return
        }
        if (!forceConnect && isReconnectSuppressed(System.currentTimeMillis(), explicitReturnEvent)) {
            return
        }
        val hasMappedCids = prefs.remapEnabled && prefs.getAllMappedCids().isNotEmpty()
        if (!hasMappedCids && !forceConnect) {
            if (activeTransport != null) {
                scope.launch {
                    synchronized(lock) {
                        val proc = processor
                        if (proc != null) {
                            proc.applyMappedDiverts(_discoveredControls.value)
                            _activeDivertedCids.value = proc.getActiveDivertedCids()
                        }
                    }
                }
            }
            return
        }
        scope.launch {
            ensureConnectedAndSync(context.applicationContext, bleAddress, forCapture = false, onCaptured = null)
        }
    }

    /**
     * Reuses the already-open verified 18B BLE GATT session to execute CHANGE_HOST(0x1814)
     * without opening a competing connectGatt(). Returns null if no matching live session is open.
     */
    fun trySwitchOnLiveSession(targetHostIndex: Int, bleAddress: String?): HostSwitchOutcome? {
        synchronized(lock) {
            val session = activeSession ?: return null
            if (!_liveConnected.value) return null
            if (bleAddress != null && activeAddress != null && !activeAddress.equals(bleAddress, ignoreCase = true)) {
                return null
            }
            DiagnosticLogBus.log("HID++-BTN", "기존 라이브 BLE 세션 재사용 → CHANGE_HOST(0x1814) ${targetHostIndex + 1}번 전송")
            markIntentionalHostSwitchAway()
            val outcome = session.setCurrentHost(targetHostIndex)
            if (outcome is HostSwitchOutcome.Switched) {
                liveCurrentHostIndex = targetHostIndex
                _currentHostIndex.value = targetHostIndex
            }
            return outcome
        }
    }

    fun startCidCapture(context: Context, bleAddress: String?, onCaptured: (Int) -> Unit) {
        if (bleAddress.isNullOrBlank()) return
        scope.launch {
            ensureConnectedAndSync(context.applicationContext, bleAddress, forCapture = true, onCaptured = onCaptured)
        }
    }

    fun stopCidCapture() {
        scope.launch {
            synchronized(lock) {
                val restored = processor?.endCaptureAndRestore().orEmpty()
                if (restored.isNotEmpty()) {
                    DiagnosticLogBus.log("HID++-BTN", "자동감지 종료: 미매핑 버튼 ${restored.size}개 divert 원복 완료")
                }
                _activeDivertedCids.value = processor?.getActiveDivertedCids().orEmpty()
            }
        }
    }

    fun closeSession() {
        synchronized(lock) {
            runCatching { processor?.endCaptureAndRestore() }
            runCatching { activeTransport?.close() }
            activeTransport = null
            activeSession = null
            activeAddress = null
            reprogFeatureIndex = 0
            wirelessStatusFeatureIndex = 0
            _activeDivertedCids.value = emptySet()
            _liveConnected.value = false
        }
    }

    private fun ensureConnectedAndSync(
        context: Context,
        bleAddress: String,
        forCapture: Boolean,
        onCaptured: ((Int) -> Unit)?
    ) {
        synchronized(lock) {
            val prefs = AppPreferences(context)
            if (activeTransport != null && activeAddress.equals(bleAddress, ignoreCase = true) && activeSession != null && _liveConnected.value) {
                val controls = _discoveredControls.value
                val proc = processor
                if (proc != null && controls.isNotEmpty()) {
                    if (forCapture && onCaptured != null) {
                        val list = proc.beginCapture(controls, onCaptured)
                        DiagnosticLogBus.log("HID++-BTN", "자동감지(0x1B04) 임시 divert 활성화: ${list.joinToString { "0x%04X".format(it) }.ifEmpty { "기존 매핑 재사용" }}")
                    } else {
                        val diverted = proc.applyMappedDiverts(controls)
                        _activeDivertedCids.value = proc.getActiveDivertedCids()
                        DiagnosticLogBus.log("HID++-BTN", "저장된 HID++ 매핑 divert 갱신: ${diverted.joinToString { "0x%04X".format(it) }.ifEmpty { "없음" }}")
                    }
                }
                return
            }

            closeSession()
            val openRes = BleHidppTransport.connectAndOpen(context, bleAddress, dumpAllServices = false)
            if (openRes.isFailure) {
                DiagnosticLogBus.log("HID++-BTN", "상시 리스너 연결 실패: ${openRes.exceptionOrNull()?.message}")
                return
            }

            val transport = openRes.getOrThrow()
            val session = HidppSession(transport, deviceIndex = HidppPacket.DIRECT_DEVICE_INDEX)
            val ping = transport.probeHidppFraming(session)
            if (ping.isFailure) {
                DiagnosticLogBus.log("HID++-BTN", "상시 리스너 Ping 실패: ${ping.exceptionOrNull()?.message}")
                transport.close()
                return
            }

            // Publish verified BLE Vendor HID++ state immediately so UI never stays UNKNOWN
            val proto = ping.getOrThrow()
            _verifiedCapability.value = if (transport.isVendorService) {
                kr.logiswitch.data.HidppControlCapability.BLE_VENDOR_HIDPP
            } else {
                kr.logiswitch.data.HidppControlCapability.AVAILABLE_BLE
            }
            _verifiedProtocolVersion.value = "v${proto.major}.${proto.minor}"

            // Read real host count & current host index from 0x1815 HOSTS_INFO or 0x1814 CHANGE_HOST
            session.getHostsInfo().onSuccess { hi ->
                liveHostCount = hi.hostCount.coerceIn(1, 3)
                liveCurrentHostIndex = hi.currentHostIndex.coerceIn(0, 2)
                _hostCount.value = liveHostCount
                _currentHostIndex.value = liveCurrentHostIndex
                prefs.confirmedHostIndex = liveCurrentHostIndex
                prefs.localDeviceChannelIndex = liveCurrentHostIndex
                DiagnosticLogBus.log("HID++-BTN", "HOSTS_INFO(0x1815): 현재 ${hi.currentHostIndex + 1} / 총 ${hi.hostCount}개 채널")
            }.onFailure {
                session.getHostInfo().onSuccess { ci ->
                    liveHostCount = ci.hostCount.coerceIn(1, 3)
                    liveCurrentHostIndex = ci.currentHostIndex.coerceIn(0, 2)
                    _hostCount.value = liveHostCount
                    _currentHostIndex.value = liveCurrentHostIndex
                    prefs.confirmedHostIndex = liveCurrentHostIndex
                    prefs.localDeviceChannelIndex = liveCurrentHostIndex
                    DiagnosticLogBus.log("HID++-BTN", "CHANGE_HOST(0x1814) getHostInfo: 현재 ${ci.currentHostDisplayNumber} / 총 ${ci.hostCount}개 채널")
                }
            }

            val reprogRes = session.enumerateReprogControls()
            if (reprogRes.isFailure) {
                DiagnosticLogBus.log("HID++-BTN", "0x1B04 버튼 열거 실패: ${reprogRes.exceptionOrNull()?.message}")
                transport.close()
                return
            }

            val (featIdx, controls) = reprogRes.getOrThrow()
            reprogFeatureIndex = featIdx
            _discoveredControls.value = controls
            DiagnosticLogBus.log(
                "HID++-BTN",
                "0x1B04 동적 탐색 완료(idx=0x%02X, 총 ${controls.size}개, divertable=${controls.count { it.isDivertable && !it.isProtectedPrimaryClick }}개)".format(featIdx)
            )
            controls.forEach { c ->
                DiagnosticLogBus.log(
                    "HID++-BTN",
                    "  CID=${c.cidHex} task=0x%04X divert=${c.isDivertable} reprog=${c.isReprogrammable}".format(c.taskId)
                )
            }

            wirelessStatusFeatureIndex = session.resolveFeature(HidppFeatureId.WIRELESS_DEVICE_STATUS)
                .getOrNull()?.featureIndex ?: 0

            val proc = HidppButtonEventProcessor(
                getMappedAction = { cid -> prefs.getCidAction(cid) },
                setDivert = { cid, divert -> session.setCidDivert(featIdx, cid, divert) },
                onSwitchHost = { hostIdx ->
                    lastHidppTriggerMs.set(System.currentTimeMillis())
                    markIntentionalHostSwitchAway()
                    scope.launch {
                        DiagnosticLogBus.log("HID++-BTN", "0x1B04 트리거 → 0x1814 CHANGE_HOST(${hostIdx + 1}번) 즉시 전송")
                        val out = session.setCurrentHost(hostIdx)
                        if (out is HostSwitchOutcome.Switched) {
                            prefs.confirmedHostIndex = hostIdx
                            liveCurrentHostIndex = hostIdx
                            _currentHostIndex.value = hostIdx
                            DiagnosticLogBus.log("HID++-BTN", "호스트 ${hostIdx + 1}번 전환 성공: ${out.detail}")
                        } else if (out is HostSwitchOutcome.Failed) {
                            DiagnosticLogBus.log("HID++-BTN", "호스트 ${hostIdx + 1}번 전환 실패: ${out.reason}")
                        }
                    }
                },
                onCycleHost = {
                    lastHidppTriggerMs.set(System.currentTimeMillis())
                    markIntentionalHostSwitchAway()
                    val count = liveHostCount.coerceIn(2, 3)
                    val cur = liveCurrentHostIndex ?: prefs.confirmedHostIndex ?: prefs.localDeviceChannelIndex ?: 0
                    val next = (cur + 1) % count
                    scope.launch {
                        DiagnosticLogBus.log("HID++-BTN", "0x1B04 순환 트리거(현재=${cur + 1}번 → 다음=${next + 1}번) → 0x1814 전송")
                        val out = session.setCurrentHost(next)
                        if (out is HostSwitchOutcome.Switched) {
                            prefs.confirmedHostIndex = next
                            liveCurrentHostIndex = next
                            _currentHostIndex.value = next
                            DiagnosticLogBus.log("HID++-BTN", "순환 전환(${next + 1}번) 성공: ${out.detail}")
                        } else if (out is HostSwitchOutcome.Failed) {
                            DiagnosticLogBus.log("HID++-BTN", "순환 전환(${next + 1}번) 실패: ${out.reason}")
                        }
                    }
                },
                onSystemAction = { action -> systemActionHandler?.invoke(action) == true }
            )

            transport.onUnsolicitedPacket = { pkt ->
                if (pkt.featureIndex == reprogFeatureIndex && pkt.functionId == 0) {
                    proc.onDivertedButtonsEvent(pkt)
                } else if (wirelessStatusFeatureIndex != 0 &&
                    pkt.featureIndex == wirelessStatusFeatureIndex &&
                    pkt.functionId == 0 &&
                    pkt.payload.isNotEmpty() &&
                    (pkt.payload[0].toInt() and 0xFF) == 0x01
                ) {
                    scope.launch {
                        DiagnosticLogBus.log("HID++-BTN", "0x1D4B 기기 복귀 감지 → 저장된 0x1B04 divert 재적용")
                        val reapplied = proc.applyMappedDiverts(_discoveredControls.value, forceReapply = true)
                        _activeDivertedCids.value = proc.getActiveDivertedCids()
                        DiagnosticLogBus.log("HID++-BTN", "복귀 재적용 완료: ${reapplied.joinToString { "0x%04X".format(it) }.ifEmpty { "없음" }}")
                    }
                }
            }

            transport.onDisconnected = { status ->
                if (status == 19) {
                    markIntentionalHostSwitchAway()
                    DiagnosticLogBus.log("HID++-BTN", "마우스가 다른 호스트로 전환되어 연결 종료됨 (status=19 PEER_USER) — 즉시 재연결 생략, 복귀 이벤트 대기")
                } else {
                    DiagnosticLogBus.log("HID++-BTN", "라이브 BLE 세션 연결 해제됨 (status=$status)")
                }
                _liveConnected.value = false
                _activeDivertedCids.value = emptySet()
            }

            activeTransport = transport
            activeSession = session
            activeAddress = bleAddress
            processor = proc
            _liveConnected.value = true

            val applied = proc.applyMappedDiverts(controls)
            _activeDivertedCids.value = proc.getActiveDivertedCids()
            DiagnosticLogBus.log("HID++-BTN", "초기 0x1B04 divert 적용 완료: ${applied.joinToString { "0x%04X".format(it) }.ifEmpty { "없음" }}")

            if (forCapture && onCaptured != null) {
                val list = proc.beginCapture(controls, onCaptured)
                DiagnosticLogBus.log("HID++-BTN", "자동감지(0x1B04) 임시 divert 활성화: ${list.joinToString { "0x%04X".format(it) }}")
            }
        }
    }
}
