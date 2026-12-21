package kr.logiswitch.transport

import android.content.Context
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.TransportKind
import kr.logiswitch.engine.GroupDeviceTarget
import kr.logiswitch.engine.GroupSwitchReport
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.MultiDeviceGroupSwitcher
import java.io.Closeable

/**
 * Coordinates real-time BLE/USB/InputDevice discovery and executes single or multi-device group host switches.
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
            otherPairedBluetooth = applySelection(raw.otherPairedBluetooth)
        )

        val autoSelected = updated.allPeripherals.filter { it.selectedForGroup && it.transportKind != TransportKind.INPUT_LIVE }
        if (savedGroup.isEmpty() && autoSelected.isNotEmpty()) {
            prefs.selectedGroupDeviceIds = autoSelected.map { it.id }.toSet()
        }
        val primaryCandidate = updated.connectedPeripherals.firstOrNull { it.isLogitech && it.transportKind != TransportKind.INPUT_LIVE }
            ?: switchable.firstOrNull { it.isLogitech }
            ?: switchable.firstOrNull()
        if (prefs.primaryDeviceId == null && primaryCandidate != null) {
            prefs.primaryDeviceId = primaryCandidate.id
        }

        cachedSnapshot = updated
        return updated
    }

    fun refreshDevices(includeAllBt: Boolean = false): List<LogiDeviceEntry> {
        val snap = refreshSnapshot()
        return if (includeAllBt) snap.allDevices else snap.allPeripherals
    }

    fun getCachedSnapshot(): DeviceDiscoverySnapshot {
        return if (cachedSnapshot.allDevices.isEmpty()) refreshSnapshot() else cachedSnapshot
    }

    /**
     * Switches either the full selected Logitech group or the primary device to [targetHostIndex] (0, 1, 2).
     */
    fun switchToHost(targetHostIndex: Int, useGroup: Boolean = prefs.groupSwitchMode): GroupSwitchReport {
        val snap = if (cachedSnapshot.allPeripherals.isEmpty()) refreshSnapshot() else cachedSnapshot
        val switchableDevices = snap.allPeripherals.filter {
            it.transportKind == TransportKind.USB_RECEIVER || it.transportKind == TransportKind.BLE
        }

        val targetsList = if (useGroup) {
            val selected = switchableDevices.filter { prefs.selectedGroupDeviceIds.contains(it.id) }
            selected.ifEmpty {
                switchableDevices.filter { it.isLogitech && it.connected }
                    .ifEmpty { switchableDevices.filter { it.isLogitech } }
            }
        } else {
            val primary = prefs.primaryDeviceId
            switchableDevices.filter { it.id == primary }
                .ifEmpty { switchableDevices.filter { it.isLogitech && it.connected }.take(1) }
                .ifEmpty { switchableDevices.filter { it.isLogitech }.take(1) }
        }

        val channelName = prefs.getChannelName(targetHostIndex)
        if (targetsList.isEmpty()) {
            val msg = "전환할 로지텍 기기가 연결되어 있지 않습니다."
            DiagnosticLogBus.log("SWITCH", msg)
            DiagnosticLogBus.setLastSwitchSummary(msg)
            return GroupSwitchReport(targetHostIndex, emptyList())
        }

        DiagnosticLogBus.log(
            "SWITCH",
            "${targetHostIndex + 1}번($channelName) 전환 시작 (${if (useGroup) "동시 전환" else "단독"}, 대상 ${targetsList.size}대)"
        )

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
                            BleHidppTransport.connectAndOpen(context, addr, dumpAllServices = false).map { tr ->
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

        if (report.successCount > 0) {
            prefs.lastActiveHostIndex = targetHostIndex
        }

        val summary = if (report.successCount > 0) {
            "${report.targetHostDisplayNumber}번 ($channelName) 전환 완료"
        } else {
            "${report.targetHostDisplayNumber}번 ($channelName) 전환 실패 — 기기 연결을 확인해주세요"
        }

        val detailLog = buildString {
            append("호스트 ${report.targetHostDisplayNumber}번($channelName) 전환 결과: ")
            append("성공 ${report.successCount} / 실패 ${report.failureCount}\n")
            report.results.forEach { r ->
                val mark = if (r.success) "✅" else "❌"
                append("$mark ${r.displayName} (${r.elapsedMs}ms): ${r.message}\n")
            }
        }.trim()

        DiagnosticLogBus.log("SWITCH", detailLog)
        DiagnosticLogBus.setLastSwitchSummary(summary)
        return report
    }

    fun cycleNextHost(useGroup: Boolean = prefs.groupSwitchMode): GroupSwitchReport {
        val next = (prefs.lastActiveHostIndex + 1) % 3
        return switchToHost(next, useGroup)
    }
}
