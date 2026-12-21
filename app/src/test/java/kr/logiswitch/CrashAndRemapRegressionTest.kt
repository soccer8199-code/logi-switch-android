package kr.logiswitch

import android.view.KeyEvent
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.engine.HidppFeatureId
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HidppTransport
import kr.logiswitch.engine.HostSwitchOutcome
import kr.logiswitch.engine.ReportType
import kr.logiswitch.service.KeyRemapRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashAndRemapRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun preCrashLogsAndCrashSummarySurviveColdRestartAndRedactIdentifiers() {
        val dir = tempFolder.newFolder("files_dir")
        DiagnosticLogBus.resetInMemoryForTest()
        DiagnosticLogBus.initWithDirectory(dir)

        // Pre-execution log before risky BLE call
        DiagnosticLogBus.log("BLE-DIAG", "=== BLE GATT 진단 시작 (AA:BB:CC:DD:EE:FF) ===")
        DiagnosticLogBus.log("SWITCH", "[STEP 3 · BLE] MX Master 4 GATT 연결 시도 /dev/bus/usb/001/002")

        // Simulate uncaught SecurityException on BLE Binder/IO thread
        val simulatedCrash = SecurityException("BLUETOOTH_CONNECT denied for 11:22:33:44:55:66")
        DiagnosticLogBus.recordCrashToDisk(dir, "v0.3.3(6)", "DefaultDispatcher-worker-1", simulatedCrash)

        // Simulate forced process kill & cold restart
        DiagnosticLogBus.resetInMemoryForTest()
        assertTrue(DiagnosticLogBus.logs.value.isEmpty())

        DiagnosticLogBus.initWithDirectory(dir)

        val recoveredLogs = DiagnosticLogBus.fullLogText()
        val recoveredCrash = DiagnosticLogBus.lastCrashSummary.value

        assertTrue(recoveredLogs.contains("BLE GATT 진단 시작"))
        assertTrue(recoveredLogs.contains("STEP 3"))
        assertNotNull(recoveredCrash)
        assertTrue(recoveredCrash!!.contains("SecurityException"))

        // Privacy: zero raw MACs or USB device paths survived
        assertFalse(recoveredLogs.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(recoveredLogs.contains("11:22:33:44:55:66"))
        assertFalse(recoveredLogs.contains("/dev/bus/usb/001/002"))
        assertFalse(recoveredCrash.contains("11:22:33:44:55:66"))
    }

    @Test
    fun keyRemapPipelineRoutesThroughHidppAndNeverFakesSuccessOrLogsTextKeys() {
        val dir = tempFolder.newFolder("remap_files")
        DiagnosticLogBus.resetInMemoryForTest()
        DiagnosticLogBus.initWithDirectory(dir)

        // Mock HID++ transport that supports CHANGE_HOST(0x1814) at index 0x09
        val fakeHidpp = object : HidppTransport {
            override val transportName = "MockBLE"
            override val preferredReportType = ReportType.LONG
            private var lastReq: HidppPacket? = null

            override fun send(packet: HidppPacket): Result<Unit> {
                lastReq = packet
                return Result.success(Unit)
            }

            override fun receive(timeoutMs: Long): Result<HidppPacket?> {
                val req = lastReq ?: return Result.success(null)
                // Root getFeature(0x1814) -> feature index 0x09
                if (req.featureIndex == 0x00 && req.functionId == 0x00) {
                    val featId = ((req.payload[0].toInt() and 0xFF) shl 8) or (req.payload[1].toInt() and 0xFF)
                    val idx = if (featId == HidppFeatureId.CHANGE_HOST) 0x09 else 0x00
                    return Result.success(
                        HidppPacket(ReportType.LONG, req.deviceIndex, 0x00, 0x00, req.softwareId, byteArrayOf(idx.toByte(), 0x00, 0x01))
                    )
                }
                // CHANGE_HOST setCurrentHost -> ACK
                if (req.featureIndex == 0x09 && req.functionId == 0x01) {
                    return Result.success(
                        HidppPacket(ReportType.LONG, req.deviceIndex, 0x09, 0x01, req.softwareId, byteArrayOf())
                    )
                }
                return Result.success(null)
            }
        }
        val session = HidppSession(fakeHidpp)

        val router = KeyRemapRouter(
            isRemapEnabled = { true },
            getActionForKeyCode = { code ->
                when (code) {
                    KeyEvent.KEYCODE_FORWARD -> MappedAction.SWITCH_HOST_2
                    KeyEvent.KEYCODE_BACK -> MappedAction.SWITCH_HOST_3
                    KeyEvent.KEYCODE_BUTTON_3 -> MappedAction.SWITCH_HOST_1
                    else -> MappedAction.NONE
                }
            },
            executeHostSwitch = { hostIdx ->
                when (hostIdx) {
                    1 -> {
                        // Channel 2 succeeds through real HidppSession
                        when (val out = session.setCurrentHost(1)) {
                            is HostSwitchOutcome.Switched -> SwitchExecutionFeedback(true, false, "2번 전환 완료", out.detail)
                            is HostSwitchOutcome.Failed -> SwitchExecutionFeedback(false, false, "2번 실패", out.reason, "CHANGE_HOST")
                        }
                    }
                    2 -> {
                        // Channel 3 fails honestly (must NEVER report succeeded=true)
                        SwitchExecutionFeedback(
                            succeeded = false,
                            blockedByAndroidOs = true,
                            title = "3번 전환 실패",
                            detail = "HID++ 특성 미노출",
                            failureStage = "HID++ 특성 탐색"
                        )
                    }
                    else -> throw SecurityException("Simulated OS BLE permission exception")
                }
            },
            executeCycleHost = { SwitchExecutionFeedback(false, false, "미지원", "테스트") },
            executeSystemAction = { true }
        )

        // 1. Printable text key (KEYCODE_A) must NEVER be recorded in input monitor
        val textRes = router.handleKeyEvent(KeyEvent.KEYCODE_A, KeyEvent.ACTION_DOWN, 0, "KEYCODE_A", "BT5.0Keyboard", "DOWN")
        assertFalse(textRes.consumed)
        assertTrue("Printable text keys must never be stored in input monitor", DiagnosticLogBus.inputEvents.value.isEmpty())

        // 2. Mapped KEYCODE_FORWARD -> Channel 2 -> real HID++ ACK success
        val ch2Res = router.handleKeyEvent(KeyEvent.KEYCODE_FORWARD, KeyEvent.ACTION_DOWN, 0, "KEYCODE_FORWARD", "MX Master 4", "DOWN")
        assertTrue(ch2Res.consumed)
        assertEquals(MappedAction.SWITCH_HOST_2, ch2Res.actionExecuted)
        assertTrue(ch2Res.feedback!!.succeeded)

        // Matching ACTION_UP is consumed cleanly
        val ch2Up = router.handleKeyEvent(KeyEvent.KEYCODE_FORWARD, KeyEvent.ACTION_UP, 0, "KEYCODE_FORWARD", "MX Master 4", "UP")
        assertTrue(ch2Up.consumed)

        // 3. Mapped KEYCODE_BACK -> Channel 3 -> honest failure (never faked)
        val ch3Res = router.handleKeyEvent(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_DOWN, 0, "KEYCODE_BACK", "MX Master 4", "DOWN")
        assertTrue(ch3Res.consumed)
        assertFalse(ch3Res.feedback!!.succeeded)
        assertEquals("HID++ 특성 탐색", ch3Res.feedback!!.failureStage)

        // 4. Unexpected SecurityException in switch executor is caught safely (no crash!)
        val ch1Err = router.handleKeyEvent(KeyEvent.KEYCODE_BUTTON_3, KeyEvent.ACTION_DOWN, 0, "KEYCODE_BUTTON_3", "MX Master 4", "DOWN")
        assertTrue(ch1Err.consumed)
        assertFalse(ch1Err.feedback!!.succeeded)
        assertTrue(ch1Err.feedback!!.detail.contains("SecurityException"))
    }
}
