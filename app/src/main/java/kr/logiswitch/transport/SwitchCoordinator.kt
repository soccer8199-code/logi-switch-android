package kr.logiswitch.transport

import android.content.Context
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.HidppControlCapability
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.data.TransportKind
import kr.logiswitch.engine.GroupDeviceTarget
import kr.logiswitch.engine.GroupSwitchReport
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.MultiDeviceGroupSwitcher
import java.io.Closeable

data class SwitchAttemptOutcome(
    val report: GroupSwitchReport,
    val feedback: SwitchExecutionFeedback,
    val detectedCapability: HidppControlCapability
)

/**
 * Coordinates real-time BLE/USB/InputDevice discovery and executes single or multi-device group host switches.
 * Reports exact root-cause failures (e.g., Android OS BLE HOGP 0x1812 block) without ever faking success.
 */
class SwitchCoordinator(private val context: Context) {
    private val prefs = AppPreferences(context)
    private val groupSwitcher = MultiDeviceGroupSwitcher()

    @Volatile
    private var cachedSnapshot: DeviceDiscoverySnapshot = DeviceDiscoverySnapshot()

    fun refreshSnapshot(): DeviceDiscoverySnapshot {
        val raw = DeviceDiscoveryManager.scan(context)
        val switchable = raw.allPeripherals.filter {
            it.transportKind == TransportKind.USB_RECEIVER || it.transportKind == TransportKind.BLE
        }

        val savedGroup = prefs.selectedGroupDeviceIds
        fun applySelection(list: List<LogiDeviceEntry>): List<LogiDeviceEntry> = list.map { entry ->
            val selected = if (savedGroup.isEmpty()) {
                entry.transportKind == TransportKind.USB_RECEIVER || entry.isLogitech
            } else {
                savedGroup.contains(entry.id)
            }
            entry.copy(selectedForGroup = selected)
        }

        val updated = DeviceDiscoverySnapshot(
            connectedPeripherals = applySelection(raw.connectedPeripherals),
            disconnectedPeripherals = applySelection(raw.disconnectedPeripherals),
            coverAndTouchpadDevices = raw.coverAndTouchpadDevices,
            otherPairedBluetooth = applySelection(raw.otherPairedBluetooth)
        )

        val autoSelected = updated.allPeripherals.filter {
            it.selectedForGroup && it.transportKind != TransportKind.INPUT_LIVE
        }
        if (savedGroup.isEmpty() && autoSelected.isNotEmpty()) {
            prefs.selectedGroupDeviceIds = autoSelected.map { it.id }.toSet()
        }
        val primaryCandidate = updated.connectedPeripherals.firstOrNull {
            it.isLogitech && it.transportKind != TransportKind.INPUT_LIVE
        } ?: switchable.firstOrNull { it.isLogitech }
            ?: switchable.firstOrNull()
        if (primaryCandidate != null && (prefs.primaryDeviceId == null || !updated.connectedPeripherals.any { it.id == prefs.primaryDeviceId })) {
            prefs.primaryDeviceId = primaryCandidate.id
        }

        cachedSnapshot = updated
        return updated
    }

    fun detectFastCapability(snapshot: DeviceDiscoverySnapshot): HidppControlCapability {
        val hasConnectedUsb = snapshot.connectedPeripherals.any { it.transportKind == TransportKind.USB_RECEIVER }
        if (hasConnectedUsb) return HidppControlCapability.AVAILABLE_USB
        return HidppControlCapability.UNKNOWN
    }

    /**
     * Switches either the full selected Logitech group or the primary connected device to [targetHostIndex] (0, 1, 2).
     */
    fun switchToHostDetailed(
        targetHostIndex: Int,
        useGroup: Boolean = prefs.groupSwitchMode
    ): SwitchAttemptOutcome {
        val snap = if (cachedSnapshot.allPeripherals.isEmpty()) refreshSnapshot() else cachedSnapshot
        val connectedSwitchable = snap.connectedPeripherals.filter {
            it.transportKind == TransportKind.USB_RECEIVER || it.transportKind == TransportKind.BLE
        }
        val allSwitchable = snap.allPeripherals.filter {
            it.transportKind == TransportKind.USB_RECEIVER || it.transportKind == TransportKind.BLE
        }

        // Always prioritize currently CONNECTED Logitech targets over disconnected stale pairings!
        val targetsList = if (useGroup) {
            val selectedConnected = connectedSwitchable.filter { prefs.selectedGroupDeviceIds.contains(it.id) && it.isLogitech }
            selectedConnected.ifEmpty {
                connectedSwitchable.filter { it.isLogitech }
            }.ifEmpty {
                allSwitchable.filter { it.isLogitech }
            }
        } else {
            val primary = prefs.primaryDeviceId
            connectedSwitchable.filter { it.id == primary }
                .ifEmpty { connectedSwitchable.filter { it.isLogitech }.take(1) }
                .ifEmpty { allSwitchable.filter { it.isLogitech }.take(1) }
        }

        val channelName = prefs.getChannelName(targetHostIndex)
        if (targetsList.isEmpty()) {
            val msg = "전환할 수 있는 로지텍 기기(Bluetooth 또는 USB-C Bolt)가 감지되지 않았습니다."
            DiagnosticLogBus.log("SWITCH", msg)
            DiagnosticLogBus.setLastSwitchSummary(msg)
            return SwitchAttemptOutcome(
                report = GroupSwitchReport(targetHostIndex, emptyList()),
                feedback = SwitchExecutionFeedback(
                    succeeded = false,
                    blockedByAndroidOs = false,
                    title = "${targetHostIndex + 1}번 ($channelName) 전환 불가",
                    detail = msg
                ),
                detectedCapability = HidppControlCapability.UNKNOWN
            )
        }

        DiagnosticLogBus.log(
            "SWITCH",
            "${targetHostIndex + 1}번($channelName) 전환 시작 (${if (useGroup) "동시 전환" else "단독"}, 대상 ${targetsList.joinToString { it.displayName }})"
        )

        var blockedByOs = false
        var usedUsbSuccess = false
        var usedBleSuccess = false
        val openResources = mutableListOf<Closeable>()

        val groupTargets = targetsList.map { entry ->
            GroupDeviceTarget(
                id = entry.id,
                displayName = entry.displayName,
                deviceIndex = if (entry.transportKind == TransportKind.USB_RECEIVER) {
                    entry.usbSlotIndex
                } else {
                    HidppPacket.DIRECT_DEVICE_INDEX
                },
                sessionFactory = {
                    when (entry.transportKind) {
                        TransportKind.BLE -> {
                            val addr = entry.bleAddress
                                ?: return@GroupDeviceTarget Result.failure(IllegalStateException("BLE 주소 없음"))
                            val res = BleHidppTransport.connectAndOpen(context, addr, dumpAllServices = false)
                            if (res.exceptionOrNull() is BleHidppBlockedException) {
                                blockedByOs = true
                            }
                            res.map { tr ->
                                openResources += tr
                                HidppSession(tr, deviceIndex = HidppPacket.DIRECT_DEVICE_INDEX)
                            }
                        }
                        TransportKind.USB_RECEIVER -> {
                            val usbDev = UsbHidppTransport.listConnectedReceivers(context)
                                .firstOrNull { it.deviceName == entry.usbDeviceName }
                                ?: return@GroupDeviceTarget Result.failure(IllegalStateException("USB 수신기 연결 끊김"))
                            UsbHidppTransport.open(context, usbDev).map { tr ->
                                openResources += tr
                                HidppSession(tr, deviceIndex = entry.usbSlotIndex)
                            }
                        }
                        TransportKind.INPUT_LIVE -> {
                            Result.failure(IllegalStateException("직접 제어 불가 입력 장치"))
                        }
                    }
                }
            )
        }

        val report = try {
            groupSwitcher.switchGroup(groupTargets, targetHostIndex)
        } finally {
            openResources.forEach { runCatching { it.close() } }
        }

        report.results.forEach { r ->
            val src = targetsList.firstOrNull { it.id == r.deviceId }
            if (r.success) {
                if (src?.transportKind == TransportKind.USB_RECEIVER) usedUsbSuccess = true
                if (src?.transportKind == TransportKind.BLE) usedBleSuccess = true
            } else if (r.message.contains("HOGP") || r.message.contains("안드로이드 OS")) {
                blockedByOs = true
            }
        }

        // Only update confirmedHostIndex when HID++ switch genuinely succeeded (never fake success!)
        if (report.successCount > 0) {
            prefs.confirmedHostIndex = targetHostIndex
        }

        val capability = when {
            usedUsbSuccess -> HidppControlCapability.AVAILABLE_USB
            usedBleSuccess -> HidppControlCapability.AVAILABLE_BLE
            blockedByOs -> HidppControlCapability.BLOCKED_BY_ANDROID_BLE
            else -> detectFastCapability(snap)
        }

        val firstFailureMsg = report.results.firstOrNull { !it.success }?.message
        val feedback = when {
            report.successCount > 0 -> SwitchExecutionFeedback(
                succeeded = true,
                blockedByAndroidOs = false,
                title = "${report.targetHostDisplayNumber}번 ($channelName) 전환 명령 전송 완료",
                detail = report.results.joinToString("\n") { r ->
                    "${if (r.success) "성공" else "실패"} · ${r.displayName}: ${r.message}"
                }
            )
            blockedByOs -> SwitchExecutionFeedback(
                succeeded = false,
                blockedByAndroidOs = true,
                title = "Bluetooth 직결 전환 불가 (안드로이드 OS 차단)",
                detail = "안드로이드 OS가 서드파티 앱의 Bluetooth HID++(HOGP 0x1812) 접근을 차단했습니다. " +
                    "지금은 마우스 바닥의 Easy-Switch 물리 버튼으로 전환하거나, USB-C Logi Bolt 수신기를 연결해 주세요."
            )
            else -> SwitchExecutionFeedback(
                succeeded = false,
                blockedByAndroidOs = false,
                title = "${report.targetHostDisplayNumber}번 ($channelName) 전환 실패",
                detail = firstFailureMsg ?: "기기에서 HID++ 응답을 받지 못했습니다. 설정 → 고급 진단에서 BLE GATT 진단을 실행해 원인을 확인하세요."
            )
        }

        val detailLog = buildString {
            append("호스트 ${report.targetHostDisplayNumber}번($channelName) 전환 결과: ")
            append("성공 ${report.successCount} / 실패 ${report.failureCount}\n")
            report.results.forEach { r ->
                val mark = if (r.success) "OK" else "FAIL"
                append("[$mark] ${r.displayName} (${r.elapsedMs}ms): ${r.message}\n")
            }
        }.trim()

        DiagnosticLogBus.log("SWITCH", detailLog)
        DiagnosticLogBus.setLastSwitchSummary(feedback.title)
        return SwitchAttemptOutcome(report, feedback, capability)
    }

    fun switchToHost(targetHostIndex: Int, useGroup: Boolean = prefs.groupSwitchMode): GroupSwitchReport {
        return switchToHostDetailed(targetHostIndex, useGroup).report
    }

    fun cycleNextHost(useGroup: Boolean = prefs.groupSwitchMode): GroupSwitchReport {
        val current = prefs.confirmedHostIndex ?: prefs.localDeviceChannelIndex ?: 0
        val next = (current + 1) % 3
        return switchToHost(next, useGroup)
    }
}
