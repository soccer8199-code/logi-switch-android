package kr.logiswitch

import android.bluetooth.BluetoothGatt
import android.view.KeyEvent
import android.view.MotionEvent
import kr.logiswitch.data.DefaultRemappableButtons
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.engine.BleWireFraming
import kr.logiswitch.engine.HidppCommands
import kr.logiswitch.engine.HidppFeatureId
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HidppTransport
import kr.logiswitch.engine.HostSwitchOutcome
import kr.logiswitch.engine.ReportType
import kr.logiswitch.engine.ReprogControlInfo
import kr.logiswitch.transport.BleHidppTransport
import kr.logiswitch.transport.BleWriteRejectedException
import kr.logiswitch.transport.HidppButtonEventProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Ble18ByteAndReprogControlsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun decodesRealCaptured18ByteMxMaster4Notification() {
        // Real Tab S9 Ultra BLE-RX log: 04 00 01 01 01 00 00 00 00 00 00 00 00 00 00 00 00 00
        val raw18 = byteArrayOf(
            0x04, 0x00, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        assertEquals(18, raw18.size)

        val decoded = HidppPacket.decodeAuto(raw18).getOrThrow()
        assertEquals(ReportType.LONG, decoded.reportType)
        assertEquals(HidppPacket.DIRECT_DEVICE_INDEX, decoded.deviceIndex)
        assertEquals(0x04, decoded.featureIndex)
        assertEquals(0x00, decoded.functionId)
        assertEquals(0x00, decoded.softwareId)
        assertEquals(0x01, decoded.payload[0].toInt() and 0xFF)
        assertEquals(0x01, decoded.payload[1].toInt() and 0xFF)
        assertEquals(0x01, decoded.payload[2].toInt() and 0xFF)

        // Round-trip back to 18B matches exact wire bytes
        assertTrue(raw18.contentEquals(decoded.toBytesBle18()))
    }

    @Test
    fun ble18ByteEndToEndPingHostsInfoReprogDivertAndChangeHost() {
        val sentFrames = mutableListOf<ByteArray>()
        var lastResponse: ByteArray? = null

        val mockBle18Transport = object : HidppTransport {
            override val transportName = "MockBle18"
            override val preferredReportType = ReportType.LONG

            override fun send(packet: HidppPacket): Result<Unit> {
                val wire18 = packet.toBytesForFraming(BleWireFraming.BLE_18B)
                assertEquals("BLE++ Vendor TX must be exact 18 bytes", 18, wire18.size)
                sentFrames += wire18

                val feat = wire18[0].toInt() and 0xFF
                val func = (wire18[1].toInt() and 0xFF) ushr 4
                val sw = wire18[1].toInt() and 0x0F

                lastResponse = when {
                    // Root Ping (feat=0x00, func=1) -> HID++ v4.5
                    feat == 0x00 && func == 1 -> HidppPacket.long(
                        0xFF, 0x00, 1, byteArrayOf(0x04, 0x05, wire18[4]), sw
                    ).toBytesBle18()

                    // Root getFeature (feat=0x00, func=0)
                    feat == 0x00 && func == 0 -> {
                        val id = ((wire18[2].toInt() and 0xFF) shl 8) or (wire18[3].toInt() and 0xFF)
                        val idx = when (id) {
                            HidppFeatureId.CHANGE_HOST -> 0x0A
                            HidppFeatureId.HOSTS_INFO -> 0x0B
                            HidppFeatureId.REPROG_CONTROLS_V4 -> 0x0C
                            else -> 0x00
                        }
                        HidppPacket.long(0xFF, 0x00, 0, byteArrayOf(idx.toByte(), 0x00, 0x01), sw).toBytesBle18()
                    }

                    // HOSTS_INFO (0x0B, func=0) -> exact real Tab S9 Ultra payload: 13 08 03 02 (3 hosts, current host idx 2 = Channel 3)
                    feat == 0x0B && func == 0 -> HidppPacket.long(
                        0xFF, 0x0B, 0, byteArrayOf(0x13, 0x08, 0x03, 0x02), sw
                    ).toBytesBle18()

                    // REPROG_CONTROLS_V4 getCount (0x0C, func=0) -> 3 controls
                    feat == 0x0C && func == 0 -> HidppPacket.long(
                        0xFF, 0x0C, 0, byteArrayOf(0x03), sw
                    ).toBytesBle18()

                    // REPROG_CONTROLS_V4 getCidInfo (0x0C, func=1)
                    feat == 0x0C && func == 1 -> {
                        val idx = wire18[2].toInt() and 0xFF
                        val cid = when (idx) {
                            0 -> ReprogControlInfo.CID_LEFT_CLICK // 0x0050 (must NEVER be diverted!)
                            1 -> ReprogControlInfo.CID_GESTURE_BUTTON // 0x00C3
                            else -> ReprogControlInfo.CID_THUMB_HAPTIC_PANEL // 0x01A0 (MX Master 4 Thumb Haptic/Actions Ring!)
                        }
                        HidppPacket.long(
                            0xFF, 0x0C, 1,
                            byteArrayOf(((cid ushr 8) and 0xFF).toByte(), (cid and 0xFF).toByte(), 0x00, 0x01, 0x30),
                            sw
                        ).toBytesBle18()
                    }

                    // REPROG_CONTROLS_V4 setCidReporting (0x0C, func=3) -> ACK
                    feat == 0x0C && func == 3 -> HidppPacket.long(0xFF, 0x0C, 3, byteArrayOf(), sw).toBytesBle18()

                    // CHANGE_HOST setCurrentHost (0x0A, func=1) -> disconnect (null reply = immediate switch)
                    feat == 0x0A && func == 1 -> null

                    else -> null
                }
                return Result.success(Unit)
            }

            override fun receive(timeoutMs: Long): Result<HidppPacket?> {
                val raw = lastResponse ?: return Result.success(null)
                lastResponse = null
                return HidppPacket.decodeAuto(raw)
            }
        }

        val session = HidppSession(mockBle18Transport)
        val ver = session.ping().getOrThrow()
        assertEquals(4, ver.major)
        assertEquals(5, ver.minor)

        val hi = session.getHostsInfo().getOrThrow()
        assertEquals(3, hi.hostCount)
        assertEquals(2, hi.currentHostIndex)

        val (reprogIdx, controls) = session.enumerateReprogControls().getOrThrow()
        assertEquals(0x0C, reprogIdx)
        assertEquals(3, controls.size)

        // Safety guard: Left Click (0x0050) and Right Click (0x0051) must ALWAYS fail divert
        assertTrue(session.setCidDivert(reprogIdx, ReprogControlInfo.CID_LEFT_CLICK, true).isFailure)
        assertTrue(session.setCidDivert(reprogIdx, ReprogControlInfo.CID_RIGHT_CLICK, true).isFailure)

        // Diverting gesture CID succeeds
        assertTrue(session.setCidDivert(reprogIdx, ReprogControlInfo.CID_SMART_SHIFT, true).isSuccess)

        // Host switch succeeds via 18B CHANGE_HOST
        val out = session.setCurrentHost(0)
        assertTrue(out is HostSwitchOutcome.Switched)
    }

    @Test
    fun gattInvalidAttributeLength13TriggersFallbackWhileWriteNotPermitted3StopsImmediately() {
        val lenErr = BleWriteRejectedException(
            initiatedCode = 0,
            callbackStatus = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, // 13
            writeType = 2,
            reason = "GATT_INVALID_ATTRIBUTE_LENGTH(13)"
        )
        assertTrue(
            "GATT_STATUS(13) must allow 18B->20B->19B framing fallback",
            BleHidppTransport.shouldRetryAlternateFraming(lenErr)
        )

        val permErr = BleWriteRejectedException(
            initiatedCode = 0,
            callbackStatus = BluetoothGatt.GATT_WRITE_NOT_PERMITTED, // 3
            writeType = 2,
            reason = "GATT_WRITE_NOT_PERMITTED(3)"
        )
        assertFalse(
            "GATT_WRITE_NOT_PERMITTED(3) must NOT retry length fallback",
            BleHidppTransport.shouldRetryAlternateFraming(permErr)
        )
    }

    @Test
    fun captureModeNeverDivertsPrimaryClicksAndRestoresUnmappedButtonsOnEnd() {
        val controls = listOf(
            ReprogControlInfo(0x0050, 0x0038, 0x31, 0, 1, 1, 0), // Left Click (protected!)
            ReprogControlInfo(0x0051, 0x0039, 0x31, 0, 1, 1, 0), // Right Click (protected!)
            ReprogControlInfo(0x0056, 0x003E, 0x31, 0, 1, 1, 0), // Forward
            ReprogControlInfo(0x00C4, 0x00A9, 0x31, 0, 1, 1, 0)  // Top Gesture
        )

        val divertCalls = mutableListOf<Pair<Int, Boolean>>()
        var switchedHost = -1

        val proc = HidppButtonEventProcessor(
            getMappedAction = { cid ->
                if (cid == 0x0056) MappedAction.SWITCH_HOST_2 else MappedAction.NONE
            },
            setDivert = { cid, on ->
                divertCalls += cid to on
                Result.success(Unit)
            },
            onSwitchHost = { switchedHost = it },
            onCycleHost = {}
        )

        var capturedCid = -1
        val divertedForCapture = proc.beginCapture(controls) { cid -> capturedCid = cid }

        // Only 0x00C4 was unmapped & non-primary -> diverted; 0x0050 & 0x0051 NEVER touched!
        assertEquals(listOf(0x00C4), divertedForCapture)
        assertFalse(divertCalls.any { it.first == 0x0050 || it.first == 0x0051 })

        // Simulate 18B divertedButtonsEvent pressing 0x00C4
        val pressEvt = HidppPacket.long(0xFF, 0x0C, 0, byteArrayOf(0x00, 0xC4.toByte()))
        proc.onDivertedButtonsEvent(pressEvt)
        assertEquals(0x00C4, capturedCid)

        // Unmapped 0x00C4 was automatically restored to divert=false after capture!
        assertTrue(divertCalls.contains(0x00C4 to false))

        // Simulate pressing mapped 0x0056 (Forward) -> triggers SWITCH_HOST_2 (hostIndex 1)
        val releaseEvt = HidppPacket.long(0xFF, 0x0C, 0, byteArrayOf(0x00, 0x00))
        proc.onDivertedButtonsEvent(releaseEvt)
        val fwdEvt = HidppPacket.long(0xFF, 0x0C, 0, byteArrayOf(0x00, 0x56))
        proc.onDivertedButtonsEvent(fwdEvt)
        assertEquals(1, switchedHost)
    }

    @Test
    fun motionButtonMappingAndVersionAwareLogArchivingPreserveCrashLog() {
        assertEquals(KeyEvent.KEYCODE_FORWARD, DefaultRemappableButtons.motionButtonToKeyCode(MotionEvent.BUTTON_FORWARD))
        assertEquals(KeyEvent.KEYCODE_BACK, DefaultRemappableButtons.motionButtonToKeyCode(MotionEvent.BUTTON_BACK))
        assertEquals(KeyEvent.KEYCODE_BUTTON_3, DefaultRemappableButtons.motionButtonToKeyCode(MotionEvent.BUTTON_TERTIARY))

        // Verify version upgrade archives old routine trace while preserving crash record
        val dir = tempFolder.newFolder("ver_logs")
        DiagnosticLogBus.resetInMemoryForTest()
        DiagnosticLogBus.initWithDirectory(dir, "v0.3.4(7)")
        DiagnosticLogBus.log("OLD", "old version routine log")
        DiagnosticLogBus.recordCrashToDisk(dir, "v0.3.4(7)", "main", IllegalStateException("old crash"))

        // Upgrade to v0.3.5(8)
        DiagnosticLogBus.resetInMemoryForTest()
        DiagnosticLogBus.initWithDirectory(dir, "v0.3.5(8)")
        assertFalse("Old version routine logs should be archived", DiagnosticLogBus.fullLogText().contains("old version routine log"))
        assertNotNull("Crash log must still be preserved across upgrade", DiagnosticLogBus.lastCrashSummary.value)
    }
}
