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
import kr.logiswitch.engine.ReprogControlInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure, testable controller for HID++ 0x1B04 button diversion, safety guards (never divert 0x0050/0x0051),
 * temporary capture-mode restore, and edge-triggered button event routing.
 */
class HidppButtonEventProcessor(
    private val getMappedAction: (cid: Int) -> MappedAction,
    private val setDivert: (cid: Int, divert: Boolean) -> Result<Unit>,
    private val onSwitchHost: (hostIndex: Int) -> Unit,
    private val onCycleHost: () -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lastPressedCids = HashSet<Int>()
    private val tempDivertedForCapture = HashSet<Int>()
    private val lastActionTimestampMs = AtomicLong(0L)

    @Volatile
    var captureCallback: ((cid: Int) -> Unit)? = null

    fun applyMappedDiverts(controls: List<ReprogControlInfo>): List<Int> {
        val diverted = mutableListOf<Int>()
        for (c in controls) {
            if (!c.isDivertable || c.isProtectedPrimaryClick) continue
            val mapped = getMappedAction(c.cid)
            if (mapped != MappedAction.NONE) {
                if (setDivert(c.cid, true).isSuccess) {
                    diverted += c.cid
                }
            }
        }
        return diverted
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
     * Edge-triggered (only fires on newly pressed CIDs) with 450ms debounce.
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

        when (action) {
            MappedAction.SWITCH_HOST_1 -> onSwitchHost(0)
            MappedAction.SWITCH_HOST_2 -> onSwitchHost(1)
            MappedAction.SWITCH_HOST_3 -> onSwitchHost(2)
            MappedAction.CYCLE_NEXT_HOST -> onCycleHost()
            else -> Unit
        }
        return firstNew
    }
}

/**
 * Singleton manager that maintains a live BLE Vendor HID++ (00010001, 18B) session for:
 * - Dynamic 0x1B04 CID enumeration (including MX Master 4 top Gesture & Actions Ring buttons)
 * - Auto-detect temporary divert & guaranteed restore
 * - Always-on background HID++ button remapping & instant 0x1814 host switching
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
    private var processor: HidppButtonEventProcessor? = null

    private val _discoveredControls = MutableStateFlow<List<ReprogControlInfo>>(emptyList())
    val discoveredControls: StateFlow<List<ReprogControlInfo>> = _discoveredControls.asStateFlow()

    private val _liveConnected = MutableStateFlow(false)
    val liveConnected: StateFlow<Boolean> = _liveConnected.asStateFlow()

    /** Shared debounce timestamp so Accessibility KeyEvent & HID++ 0x1B04 don't double-fire. */
    val lastHidppTriggerMs = AtomicLong(0L)

    fun syncIfNeeded(context: Context, bleAddress: String?) {
        val prefs = AppPreferences(context)
        val hasMappedCids = prefs.remapEnabled && prefs.getAllMappedCids().isNotEmpty()
        if (!hasMappedCids || bleAddress.isNullOrBlank()) {
            return
        }
        scope.launch {
            ensureConnectedAndSync(context.applicationContext, bleAddress, forCapture = false, onCaptured = null)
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
            if (activeTransport != null && activeAddress.equals(bleAddress, ignoreCase = true) && activeSession != null) {
                val controls = _discoveredControls.value
                val proc = processor
                if (proc != null && controls.isNotEmpty()) {
                    if (forCapture && onCaptured != null) {
                        val list = proc.beginCapture(controls, onCaptured)
                        DiagnosticLogBus.log("HID++-BTN", "자동감지(0x1B04) 임시 divert 활성화: ${list.joinToString { "0x%04X".format(it) }.ifEmpty { "기존 매핑 재사용" }}")
                    } else {
                        val diverted = proc.applyMappedDiverts(controls)
                        DiagnosticLogBus.log("HID++-BTN", "저장된 HID++ 매핑 divert 적용: ${diverted.size}개")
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
                    scope.launch {
                        DiagnosticLogBus.log("HID++-BTN", "0x1B04 버튼 트리거 → 호스트 ${hostIdx + 1}번 즉시 전환")
                        val out = session.setCurrentHost(hostIdx)
                        DiagnosticLogBus.log("HID++-BTN", "즉시 전환 결과: $out")
                    }
                },
                onCycleHost = {
                    lastHidppTriggerMs.set(System.currentTimeMillis())
                    val cur = prefs.confirmedHostIndex ?: prefs.localDeviceChannelIndex ?: 0
                    val next = (cur + 1) % 3
                    scope.launch {
                        DiagnosticLogBus.log("HID++-BTN", "0x1B04 버튼 트리거 → 순환 전환(${next + 1}번)")
                        val out = session.setCurrentHost(next)
                        DiagnosticLogBus.log("HID++-BTN", "순환 전환 결과: $out")
                    }
                }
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
                    // Device reconnected (0x1D4B status=0x01): re-apply saved 0x1B04 diverts!
                    scope.launch {
                        DiagnosticLogBus.log("HID++-BTN", "0x1D4B 기기 복귀 감지 → 저장된 0x1B04 divert 재적용")
                        proc.applyMappedDiverts(_discoveredControls.value)
                    }
                }
            }

            transport.onDisconnected = {
                _liveConnected.value = false
            }

            activeTransport = transport
            activeSession = session
            activeAddress = bleAddress
            processor = proc
            _liveConnected.value = true

            proc.applyMappedDiverts(controls)
            if (forCapture && onCaptured != null) {
                val list = proc.beginCapture(controls, onCaptured)
                DiagnosticLogBus.log("HID++-BTN", "자동감지(0x1B04) 임시 divert 활성화: ${list.joinToString { "0x%04X".format(it) }}")
            }
        }
    }
}
