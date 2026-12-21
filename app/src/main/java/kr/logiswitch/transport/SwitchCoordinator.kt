package kr.logiswitch.transport

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.HidppControlCapability
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.data.TransportKind
import kr.logiswitch.engine.DeviceSwitchResult
import kr.logiswitch.engine.GroupSwitchReport
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HostSwitchOutcome

data class SwitchAttemptOutcome(
    val report: GroupSwitchReport,
    val feedback: SwitchExecutionFeedback,
    val detectedCapability: HidppControlCapability
)

/**
 * Coordinates real-time BLE/USB/InputDevice discovery and executes single or multi-device group host switches.
 *
 * Key guarantees:
 * - Works over BLE without requiring any USB receiver.
 * - Never selects unrelated disconnected waiting devices when a connected Logitech device exists.
 * - When multiple bonded entries share the same name (e.g., 2x MX Master 4) and per-MAC BT connection
 *   was not confirmed by OS, automatically retries the alternate same-name MAC if GATT connect fails.
 * - Records an anonymized 5-step trace (permission -> target -> BLE/USB -> HID++ -> verdict) on every tap.
 */
class SwitchCoordinator(private val context: Context) {
    private val prefs = AppPreferences(context)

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
     * Executes a full traced host switch attempt to [targetHostIndex] (0, 1, 2).
     */
    fun switchToHostDetailed(
        targetHostIndex: Int,
        useGroup: Boolean = prefs.groupSwitchMode
    ): SwitchAttemptOutcome {
        return try {
            executeSwitchToHostInternal(targetHostIndex, useGroup)
        } catch (t: Throwable) {
            val channelName = runCatching { prefs.getChannelName(targetHostIndex) }.getOrDefault("채널 ${targetHostIndex + 1}")
            val errLine = "[STEP-ERR] 전환 처리 중 예기치 않은 예외(${t.javaClass.simpleName}): ${t.message}"
            DiagnosticLogBus.log("SWITCH", errLine)
            DiagnosticLogBus.setLastSwitchTrace(errLine)
            val fb = SwitchExecutionFeedback(
                succeeded = false,
                blockedByAndroidOs = false,
                title = "${targetHostIndex + 1}번 ($channelName) 전환 오류 · 내부 예외",
                detail = "${t.javaClass.simpleName}: ${t.message ?: "알 수 없는 오류"}",
                failureStage = "전환 실행 예외",
                nextAction = "앱이 종료되지 않고 기록을 보존했습니다. 진단 결과를 복사해 공유해 주세요.",
                bleAttempted = true
            )
            DiagnosticLogBus.setLastSwitchSummary(fb.title)
            SwitchAttemptOutcome(GroupSwitchReport(targetHostIndex, emptyList()), fb, HidppControlCapability.UNKNOWN)
        }
    }

    private fun executeSwitchToHostInternal(
        targetHostIndex: Int,
        useGroup: Boolean
    ): SwitchAttemptOutcome {
        val traceLines = mutableListOf<String>()
        fun recordStep(step: String, msg: String) {
            val line = "[$step] $msg"
            traceLines += line
            DiagnosticLogBus.log("SWITCH", line)
        }

        val channelName = prefs.getChannelName(targetHostIndex)
        recordStep("STEP 1 · 권한", "호스트 ${targetHostIndex + 1}번($channelName) 전환 요청 (모드=${if (useGroup) "동시 전환" else "단독"})")

        // Always refresh live snapshot before switching so stale cache never picks the wrong target
        val snap = refreshSnapshot()
        val hasBtConnect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        recordStep("STEP 1 · 권한", "BLUETOOTH_CONNECT=${if (hasBtConnect) "허용" else "미허용"}, USB 수신기=${snap.connectedPeripherals.count { it.transportKind == TransportKind.USB_RECEIVER }}개")

        val targetsList = selectTargets(
            snapshot = snap,
            primaryDeviceId = prefs.primaryDeviceId,
            selectedGroupIds = prefs.selectedGroupDeviceIds,
            useGroup = useGroup
        )

        if (targetsList.isEmpty()) {
            val reason = "현재 연결된 로지텍 전환 대상 기기가 없습니다(대기 중 기기는 오선택 방지를 위해 제외됨)."
            val next = "마우스를 이 기기에 연결한 뒤 새로고침하거나, 마우스 바닥 Easy-Switch 물리 버튼으로 전환하세요."
            recordStep("STEP 2 · 대상", reason)
            recordStep("STEP 5 · 결과", "실패 (BLE 미시도) | 다음 조치: $next")
            DiagnosticLogBus.setLastSwitchTrace(traceLines.joinToString("\n"))
            val fb = SwitchExecutionFeedback(
                succeeded = false,
                blockedByAndroidOs = false,
                title = "${targetHostIndex + 1}번 ($channelName) 전환 대상 없음",
                detail = reason,
                failureStage = "대상 선택",
                nextAction = next,
                bleAttempted = false
            )
            DiagnosticLogBus.setLastSwitchSummary(fb.title)
            return SwitchAttemptOutcome(GroupSwitchReport(targetHostIndex, emptyList()), fb, HidppControlCapability.UNKNOWN)
        }

        recordStep(
            "STEP 2 · 대상",
            "선택된 대상 ${targetsList.size}대: " + targetsList.joinToString {
                "${it.displayName}(${it.transportKind.shortBadge}, perMacBT=${it.btConfirmedConnected})"
            }
        )

        var bleAttempted = false
        var noHidppCharObserved = false
        var usedUsbSuccess = false
        var usedBleSuccess = false
        var lastFailureStage: String? = null
        var lastFailureReason: String? = null
        var lastNextAction: String? = null

        val results = mutableListOf<DeviceSwitchResult>()

        for (entry in targetsList) {
            val started = System.currentTimeMillis()
            when (entry.transportKind) {
                TransportKind.USB_RECEIVER -> {
                    recordStep("STEP 3 · USB", "${entry.displayName} USB-C 수신기 슬롯 #${entry.usbSlotIndex} 연결 시도")
                    val usbDev = UsbHidppTransport.listConnectedReceivers(context)
                        .firstOrNull { it.deviceName == entry.usbDeviceName }
                    if (usbDev == null) {
                        val msg = "USB 수신기 연결이 끊어졌습니다."
                        lastFailureStage = "USB 연결"
                        lastFailureReason = msg
                        lastNextAction = "USB-C 수신기를 다시 연결한 뒤 권한을 허용해 주세요."
                        recordStep("STEP 3 · USB", "실패: $msg")
                        results += DeviceSwitchResult(entry.id, entry.displayName, targetHostIndex, false, false, msg, System.currentTimeMillis() - started)
                        continue
                    }
                    val openRes = UsbHidppTransport.open(context, usbDev)
                    if (openRes.isFailure) {
                        val msg = openRes.exceptionOrNull()?.message ?: "USB 열기 실패"
                        lastFailureStage = "USB 연결"
                        lastFailureReason = msg
                        lastNextAction = "설정 → 고급 진단에서 USB-C 진단을 실행해 권한을 확인하세요."
                        recordStep("STEP 3 · USB", "실패: $msg")
                        results += DeviceSwitchResult(entry.id, entry.displayName, targetHostIndex, false, false, msg, System.currentTimeMillis() - started)
                        continue
                    }
                    openRes.getOrThrow().use { tr ->
                        val session = HidppSession(tr, deviceIndex = entry.usbSlotIndex)
                        recordStep("STEP 4 · HID++", "${entry.displayName} CHANGE_HOST(0x1814) → ${targetHostIndex + 1}번 전송")
                        when (val out = session.setCurrentHost(targetHostIndex)) {
                            is HostSwitchOutcome.Switched -> {
                                usedUsbSuccess = true
                                recordStep("STEP 4 · HID++", "성공: ${out.detail}")
                                results += DeviceSwitchResult(entry.id, entry.displayName, targetHostIndex, true, out.ackReceived, out.detail, System.currentTimeMillis() - started)
                            }
                            is HostSwitchOutcome.Failed -> {
                                lastFailureStage = "HID++ CHANGE_HOST(0x1814)"
                                lastFailureReason = out.reason
                                lastNextAction = "진단 결과를 복사해 확인하거나 마우스 바닥 Easy-Switch 물리 버튼으로 전환하세요."
                                recordStep("STEP 4 · HID++", "실패: ${out.reason}")
                                results += DeviceSwitchResult(entry.id, entry.displayName, targetHostIndex, false, false, out.reason, System.currentTimeMillis() - started)
                            }
                        }
                    }
                }

                TransportKind.BLE -> {
                    bleAttempted = true
                    if (!hasBtConnect) {
                        val msg = "BLUETOOTH_CONNECT 권한이 허용되지 않아 BLE 연결을 시도할 수 없습니다."
                        lastFailureStage = BleFailureStage.PERMISSION_DENIED.labelKo
                        lastFailureReason = msg
                        lastNextAction = "상단 '블루투스 권한' 배너를 눌러 권한을 허용해 주세요."
                        recordStep("STEP 3 · BLE", "중단: $msg")
                        results += DeviceSwitchResult(entry.id, entry.displayName, targetHostIndex, false, false, msg, System.currentTimeMillis() - started)
                        continue
                    }

                    // Build ordered BLE MAC candidates: primary first, plus same-name fallback ONLY if per-MAC BT state was unconfirmed
                    val bleCandidates = selectSameNameBleFallbackCandidates(snap, entry)
                    recordStep("STEP 3 · BLE", "${entry.displayName} BLE 시도 (후보 ${bleCandidates.size}개, USB 없이 직접 시도)")

                    var attemptResult: DeviceSwitchResult? = null

                    for ((idx, candidate) in bleCandidates.withIndex()) {
                        val addr = candidate.bleAddress ?: continue
                        val candTag = "후보 ${idx + 1}/${bleCandidates.size}"

                        // Reuse already-open verified 18B live GATT session first to avoid competing connectGatt()
                        val liveOutcome = HidppLiveButtonManager.trySwitchOnLiveSession(targetHostIndex, addr)
                        if (liveOutcome != null) {
                            when (liveOutcome) {
                                is HostSwitchOutcome.Switched -> {
                                    usedBleSuccess = true
                                    recordStep("STEP 4 · HID++", "[$candTag] 라이브 BLE 세션 전환 성공: ${liveOutcome.detail}")
                                    attemptResult = DeviceSwitchResult(candidate.id, candidate.displayName, targetHostIndex, true, liveOutcome.ackReceived, liveOutcome.detail, System.currentTimeMillis() - started)
                                    break
                                }
                                is HostSwitchOutcome.Failed -> {
                                    recordStep("STEP 4 · HID++", "[$candTag] 라이브 세션 실패(${liveOutcome.reason}) → 새 GATT 세션으로 재시도")
                                    HidppLiveButtonManager.closeSession()
                                }
                            }
                        }

                        recordStep("STEP 3 · BLE", "${candidate.displayName} [$candTag] GATT 연결 및 서비스 탐색 시작")

                        val openRes = BleHidppTransport.connectAndOpen(context, addr, dumpAllServices = false)
                        if (openRes.isFailure) {
                            val err = openRes.exceptionOrNull()
                            val bleErr = err as? BleOpenException
                            val stage = bleErr?.stage ?: BleFailureStage.GATT_CONNECT_FAILED
                            val reason = err?.message ?: "BLE 연결 실패"
                            recordStep("STEP 3 · BLE", "[$candTag] 실패(${stage.labelKo}): $reason")

                            if (stage == BleFailureStage.GATT_CONNECT_FAILED && idx + 1 < bleCandidates.size) {
                                recordStep("STEP 3 · BLE", "동명 기기의 다른 페어링 후보로 자동 재시도합니다.")
                                continue
                            }

                            lastFailureStage = stage.labelKo
                            lastFailureReason = reason
                            if (stage == BleFailureStage.NO_HIDPP_CHARACTERISTIC) {
                                noHidppCharObserved = true
                                lastNextAction = "현재 BLE GATT에서 HID++ 특성이 노출되지 않았습니다. " +
                                    "지금은 마우스 바닥 Easy-Switch 물리 버튼으로 전환하시고, 진단 결과를 복사해 공유해 주세요."
                            } else if (stage == BleFailureStage.CCCD_SUBSCRIPTION_FAILED) {
                                lastNextAction = "알림(CCCD) 구독 단계에서 실패했습니다(OS 전체 차단으로 단정하지 않음). " +
                                    "진단 결과를 복사해 return 코드와 콜백 status를 확인해 주세요."
                            } else {
                                lastNextAction = "마우스를 깨운 뒤 다시 시도하거나, 설정 → 고급 진단에서 'BLE GATT 진단'을 실행해 주세요."
                            }
                            attemptResult = DeviceSwitchResult(candidate.id, candidate.displayName, targetHostIndex, false, false, reason, System.currentTimeMillis() - started)
                            break
                        }

                        openRes.getOrThrow().use { tr ->
                            val session = HidppSession(tr, deviceIndex = HidppPacket.DIRECT_DEVICE_INDEX)
                            val pingRes = tr.probeHidppFraming(session)
                            if (pingRes.isFailure) {
                                val pingErr = pingRes.exceptionOrNull()
                                val isWriteRejected = pingErr is BleWriteRejectedException
                                val stageLabel = if (isWriteRejected) "BLE 특성 쓰기 거부" else "HID++ Ping 응답 타임아웃"
                                val reason = if (isWriteRejected) {
                                    "GATT 쓰기 거부/실패(응답 타임아웃 아님): ${pingErr?.message}"
                                } else {
                                    "HID++ Root Ping 응답 타임아웃 (19B/20B 시도): ${pingErr?.message}"
                                }
                                lastFailureStage = stageLabel
                                lastFailureReason = reason
                                lastNextAction = if (isWriteRejected) {
                                    "BLE 특성 쓰기 단계에서 거부되었습니다. 진단 결과를 복사해 API 반환 코드와 properties를 확인해 주세요."
                                } else {
                                    "GATT 쓰기는 완료되었으나 기기 응답이 없습니다. 진단 결과를 복사해 확인해 주세요."
                                }
                                recordStep("STEP 4 · HID++", "[$candTag] 실패($stageLabel): $reason")
                                attemptResult = DeviceSwitchResult(candidate.id, candidate.displayName, targetHostIndex, false, false, reason, System.currentTimeMillis() - started)
                            } else {
                                val ver = pingRes.getOrThrow()
                                recordStep("STEP 4 · HID++", "[$candTag] Ping 성공 (HID++ v${ver.major}.${ver.minor}, ${tr.wireFraming.label})")

                                // Query 0x1815 HOSTS_INFO & 0x1B04 REPROG_CONTROLS_V4 feature indices for diagnostics & local channel confirmation
                                session.getHostsInfo().onSuccess { hi ->
                                    recordStep("STEP 4 · HID++", "HOSTS_INFO(0x1815): 현재 ${hi.currentHostIndex + 1} / 총 ${hi.hostCount}개 채널")
                                    if (hi.currentHostIndex in 0..2 && prefs.localDeviceChannelIndex == null) {
                                        prefs.localDeviceChannelIndex = hi.currentHostIndex
                                    }
                                }
                                session.resolveFeature(kr.logiswitch.engine.HidppFeatureId.REPROG_CONTROLS_V4).onSuccess { rf ->
                                    if (rf.isSupported) {
                                        recordStep("STEP 4 · HID++", "REPROG_CONTROLS_V4(0x1B04): idx=0x%02X, ver=${rf.featureVersion}".format(rf.featureIndex))
                                    }
                                }

                                recordStep("STEP 4 · HID++", "[$candTag] CHANGE_HOST(0x1814) → ${targetHostIndex + 1}번 전송")
                                when (val out = session.setCurrentHost(targetHostIndex)) {
                                    is HostSwitchOutcome.Switched -> {
                                        usedBleSuccess = true
                                        recordStep("STEP 4 · HID++", "[$candTag] 전환 명령 전송 성공: ${out.detail}")
                                        attemptResult = DeviceSwitchResult(candidate.id, candidate.displayName, targetHostIndex, true, out.ackReceived, out.detail, System.currentTimeMillis() - started)
                                    }
                                    is HostSwitchOutcome.Failed -> {
                                        lastFailureStage = "HID++ CHANGE_HOST(0x1814)"
                                        lastFailureReason = out.reason
                                        lastNextAction = "기기가 CHANGE_HOST 명령을 거부했거나 응답이 없습니다. 진단 결과를 복사해 공유해 주세요."
                                        recordStep("STEP 4 · HID++", "[$candTag] 실패: ${out.reason}")
                                        attemptResult = DeviceSwitchResult(candidate.id, candidate.displayName, targetHostIndex, false, false, out.reason, System.currentTimeMillis() - started)
                                    }
                                }
                            }
                        }
                        break
                    }

                    if (attemptResult != null) {
                        results += attemptResult
                    }
                }

                TransportKind.INPUT_LIVE -> {
                    val msg = "실시간 입력 장치로만 감지되어 Bluetooth/USB 제어 주소가 없습니다."
                    lastFailureStage = "대상 선택"
                    lastFailureReason = msg
                    lastNextAction = "블루투스 권한을 확인하고 기기를 새로고침해 주세요."
                    recordStep("STEP 2 · 대상", msg)
                    results += DeviceSwitchResult(entry.id, entry.displayName, targetHostIndex, false, false, msg, System.currentTimeMillis() - started)
                }
            }
        }

        val report = GroupSwitchReport(targetHostIndex, results)
        if (report.successCount > 0) {
            prefs.confirmedHostIndex = targetHostIndex
        }

        val capability = when {
            usedUsbSuccess -> HidppControlCapability.AVAILABLE_USB
            usedBleSuccess -> HidppControlCapability.BLE_VENDOR_HIDPP
            noHidppCharObserved -> HidppControlCapability.BLOCKED_BY_ANDROID_BLE
            else -> detectFastCapability(snap)
        }

        val feedback = if (report.successCount > 0) {
            SwitchExecutionFeedback(
                succeeded = true,
                blockedByAndroidOs = false,
                title = "${report.targetHostDisplayNumber}번 ($channelName) 전환 명령 전송 완료",
                detail = results.joinToString("\n") { r ->
                    "${if (r.success) "성공" else "실패"} · ${r.displayName}: ${r.message}"
                },
                failureStage = null,
                nextAction = null,
                bleAttempted = bleAttempted
            )
        } else {
            val stage = lastFailureStage ?: "BLE/HID++ 통신"
            val reason = lastFailureReason ?: results.firstOrNull { !it.success }?.message ?: "원인 미확인"
            val next = lastNextAction ?: "진단 결과를 복사해 확인하고, 현재는 마우스 바닥 Easy-Switch 물리 버튼으로 전환해 주세요."
            SwitchExecutionFeedback(
                succeeded = false,
                blockedByAndroidOs = noHidppCharObserved,
                title = "${report.targetHostDisplayNumber}번 ($channelName) 전환 실패 · $stage",
                detail = reason,
                failureStage = stage,
                nextAction = next,
                bleAttempted = bleAttempted
            )
        }

        recordStep(
            "STEP 5 · 결과",
            "BLE 시도=${if (bleAttempted) "예" else "아니오"}, 성공=${report.successCount}/실패=${report.failureCount}, " +
                "단계=${feedback.failureStage ?: "완료"}, 조치=${feedback.nextAction ?: "없음"}"
        )
        DiagnosticLogBus.setLastSwitchTrace(traceLines.joinToString("\n"))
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

    companion object {
        /**
         * Pure target selector (unit-testable):
         * - Only picks currently CONNECTED Logitech devices (BLE or USB) so disconnected waiting devices
         *   (e.g., Pebble, MX Master 3S, waiting MX Master 4) are never mistakenly targeted.
         * - Works over BLE even when zero USB receivers are connected.
         */
        internal fun selectTargets(
            snapshot: DeviceDiscoverySnapshot,
            primaryDeviceId: String?,
            selectedGroupIds: Set<String>,
            useGroup: Boolean
        ): List<LogiDeviceEntry> {
            val connectedSwitchable = snapshot.connectedPeripherals.filter {
                (it.transportKind == TransportKind.USB_RECEIVER || it.transportKind == TransportKind.BLE) &&
                    it.isLogitech
            }
            if (connectedSwitchable.isEmpty()) return emptyList()

            return if (useGroup) {
                val chosen = connectedSwitchable.filter { selectedGroupIds.contains(it.id) }
                chosen.ifEmpty { connectedSwitchable }
            } else {
                connectedSwitchable.filter { it.id == primaryDeviceId }
                    .ifEmpty { connectedSwitchable.take(1) }
            }
        }

        /**
         * Pure BLE fallback candidate builder (unit-testable):
         * - If the primary entry's per-MAC BT connection was confirmed by OS (`btConfirmedConnected == true`),
         *   returns ONLY that exact entry.
         * - If connection was inferred via InputManager name match (`btConfirmedConnected == false`),
         *   includes other bonded BLE entries with the EXACT same normalized name as GATT-connect fallbacks,
         *   while strictly excluding different-named waiting devices (e.g., MX Master 3S / Pebble).
         */
        internal fun selectSameNameBleFallbackCandidates(
            snapshot: DeviceDiscoverySnapshot,
            primary: LogiDeviceEntry
        ): List<LogiDeviceEntry> {
            if (primary.transportKind != TransportKind.BLE) return listOf(primary)
            if (primary.btConfirmedConnected) return listOf(primary)

            val normPrimary = normalize(primary.displayName)
            val sameNameAlts = snapshot.disconnectedPeripherals.filter { other ->
                other.transportKind == TransportKind.BLE &&
                    other.id != primary.id &&
                    !other.bleAddress.isNullOrBlank() &&
                    normalize(other.displayName) == normPrimary
            }
            return listOf(primary) + sameNameAlts
        }

        private fun normalize(name: String): String =
            name.lowercase().replace(Regex("[^a-z0-9가-힣]"), "")
    }
}
