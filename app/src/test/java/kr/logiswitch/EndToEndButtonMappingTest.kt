package kr.logiswitch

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
import kr.logiswitch.transport.HidppButtonEventProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndToEndButtonMappingTest {

    @Test
    fun endToEndMappedDivertFlags0x03To18ByteDivertedEventToChangeHostAndUndivert0x02() {
        DiagnosticLogBus.resetInMemoryForTest()

        val txPackets = mutableListOf<ByteArray>()
        var lastReply: ByteArray? = null
        var switchedTargetHost = -1

        val mock18B = object : HidppTransport {
            override val transportName = "MockE2E18B"
            override val preferredReportType = ReportType.LONG

            override fun send(packet: HidppPacket): Result<Unit> {
                val wire18 = packet.toBytesForFraming(BleWireFraming.BLE_18B)
                assertEquals(18, wire18.size)
                txPackets += wire18

                val feat = wire18[0].toInt() and 0xFF
                val func = (wire18[1].toInt() and 0xFF) ushr 4
                val sw = wire18[1].toInt() and 0x0F

                lastReply = when {
                    feat == 0x00 && func == 0 -> {
                        val id = ((wire18[2].toInt() and 0xFF) shl 8) or (wire18[3].toInt() and 0xFF)
                        val idx = when (id) {
                            HidppFeatureId.CHANGE_HOST -> 0x0A
                            HidppFeatureId.REPROG_CONTROLS_V4 -> 0x0C
                            else -> 0x00
                        }
                        HidppPacket.long(0xFF, 0x00, 0, byteArrayOf(idx.toByte(), 0x00, 0x01), sw).toBytesBle18()
                    }
                    feat == 0x0C && func == 3 -> {
                        // ACK for setCidReporting
                        HidppPacket.long(0xFF, 0x0C, 3, byteArrayOf(), sw).toBytesBle18()
                    }
                    feat == 0x0A && func == 1 -> {
                        switchedTargetHost = wire18[2].toInt() and 0xFF
                        null // Immediate host switch drop
                    }
                    else -> null
                }
                return Result.success(Unit)
            }

            override fun receive(timeoutMs: Long): Result<HidppPacket?> {
                val raw = lastReply ?: return Result.success(null)
                lastReply = null
                return HidppPacket.decodeAuto(raw)
            }
        }

        val session = HidppSession(mock18B)
        val controls = listOf(
            ReprogControlInfo(0x0050, 0x0038, 0x31, 0, 1, 1, 0), // Left Click (protected)
            ReprogControlInfo(0x0056, 0x003E, 0x31, 0, 1, 1, 0), // Forward
            ReprogControlInfo(0x00C4, 0x00A9, 0x31, 0, 1, 1, 0)  // Top Gesture
        )

        val mappings = mutableMapOf(
            0x0056 to MappedAction.CYCLE_NEXT_HOST,
            0x00C4 to MappedAction.SWITCH_HOST_2
        )
        var nowMs = 10_000L
        var currentHost = 2 // Currently on Channel 3 (Tab S9 Ultra)

        val proc = HidppButtonEventProcessor(
            getMappedAction = { cid -> mappings[cid] ?: MappedAction.NONE },
            setDivert = { cid, on -> session.setCidDivert(0x0C, cid, on) },
            onSwitchHost = { idx ->
                val out = session.setCurrentHost(idx)
                assertTrue(out is HostSwitchOutcome.Switched)
            },
            onCycleHost = {
                val next = (currentHost + 1) % 3 // 2 -> 0 (Channel 1)
                val out = session.setCurrentHost(next)
                assertTrue(out is HostSwitchOutcome.Switched)
                currentHost = next
            },
            clockMs = { nowMs }
        )

        // 1. Apply mapped diverts -> must send flags=0x03 (divert=1 | dvalid=1) for 0x0056 and 0x00C4
        val applied = proc.applyMappedDiverts(controls)
        assertEquals(listOf(0x0056, 0x00C4), applied)
        assertEquals(setOf(0x0056, 0x00C4), proc.getActiveDivertedCids())

        val divertTx0056 = txPackets.first { (it[0].toInt() and 0xFF) == 0x0C && ((it[1].toInt() and 0xFF) ushr 4) == 3 && (it[3].toInt() and 0xFF) == 0x56 }
        assertEquals(0x03, divertTx0056[4].toInt() and 0xFF) // flags = divert(1) | dvalid(1)

        // 2. Receive real 18-byte BLE++ divertedButtonsEvent for 0x0056 (Forward -> host_cycle -> Channel 1)
        val raw18ForwardPress = byteArrayOf(
            0x0C, 0x00, 0x00, 0x56, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val decodedPress = HidppPacket.decodeAuto(raw18ForwardPress).getOrThrow()
        assertEquals(listOf(0x0056), HidppCommands.parseDivertedButtonsEvent(decodedPress))
        proc.onDivertedButtonsEvent(decodedPress)
        assertEquals(0, switchedTargetHost) // Channel 3 (idx 2) cycled -> Channel 1 (idx 0)!
        assertTrue(DiagnosticLogBus.inputEvents.value.any { it.kind == "HID++" && it.codeLabel.contains("0x0056") })

        // 3. Holding same button does NOT double-fire; releasing (0x0000) then pressing 0x00C4 -> Channel 2 (idx 1)
        val raw18Release = ByteArray(18).apply { this[0] = 0x0C; this[1] = 0x00 }
        proc.onDivertedButtonsEvent(HidppPacket.decodeAuto(raw18Release).getOrThrow())
        nowMs += 600L
        val raw18GesturePress = byteArrayOf(
            0x0C, 0x00, 0x00, 0xC4.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        proc.onDivertedButtonsEvent(HidppPacket.decodeAuto(raw18GesturePress).getOrThrow())
        assertEquals(1, switchedTargetHost) // Channel 2 (idx 1)!

        // 4. Clearing 0x00C4 mapping -> applyMappedDiverts sends undivert flags=0x02 (divert=0 | dvalid=1)
        mappings[0x00C4] = MappedAction.NONE
        proc.applyMappedDiverts(controls)
        assertFalse(proc.getActiveDivertedCids().contains(0x00C4))
        val undivertTx = txPackets.last { (it[0].toInt() and 0xFF) == 0x0C && ((it[1].toInt() and 0xFF) ushr 4) == 3 && (it[3].toInt() and 0xFF) == 0xC4 }
        assertEquals(0x02, undivertTx[4].toInt() and 0xFF)
    }

    @Test
    fun parsesRealTabS9HostsInfoBytesAndMxMaster4Cid0x01A0AndArchivesHeaderlessOldLogs() {
        // Real Tab S9 Ultra 0x1815 HOSTS_INFO RX frames:
        // 14:21:22: 0F 0A 13 08 03 02 00 ... -> hostCount=3, currentHostIndex=2 (Channel 3)
        val rawCh3 = ByteArray(18).apply {
            this[0] = 0x0F; this[1] = 0x0A; this[2] = 0x13; this[3] = 0x08; this[4] = 0x03; this[5] = 0x02
        }
        val info3 = HidppCommands.parseHostsInfoFeatureInfo(HidppPacket.decodeAuto(rawCh3).getOrThrow())
        assertEquals(0x13, info3.capabilityFlags)
        assertEquals(3, info3.hostCount)
        assertEquals(2, info3.currentHostIndex)

        // 14:23:42: 0F 0A 13 08 03 01 00 ... -> hostCount=3, currentHostIndex=1 (Channel 2)
        val rawCh2 = ByteArray(18).apply {
            this[0] = 0x0F; this[1] = 0x0A; this[2] = 0x13; this[3] = 0x08; this[4] = 0x03; this[5] = 0x01
        }
        val info2 = HidppCommands.parseHostsInfoFeatureInfo(HidppPacket.decodeAuto(rawCh2).getOrThrow())
        assertEquals(3, info2.hostCount)
        assertEquals(1, info2.currentHostIndex)

        // Verify MX Master 4 CID 0x01A0 (Thumb Haptic / Actions Ring) & 0x00C3 (Top Gesture) labels
        assertTrue(ReprogControlInfo.describeCidKo(0x01A0).contains("엄지"))
        assertTrue(ReprogControlInfo.describeCidKo(0x00C3).contains("제스처"))

        // Verify 0x01A0 divertedButtonsEvent (18B, swId=0x00) decodes big-endian 0x01A0 accurately
        val rawThumbPress = ByteArray(18).apply {
            this[0] = 0x0D; this[1] = 0x00; this[2] = 0x01; this[3] = 0xA0.toByte()
        }
        val thumbCids = HidppCommands.parseDivertedButtonsEvent(HidppPacket.decodeAuto(rawThumbPress).getOrThrow())
        assertEquals(listOf(0x01A0), thumbCids)

        // Verify headerless pre-v0.3.5 log file is archived cleanly on upgrade to v0.3.6(9)
        val dir = java.nio.file.Files.createTempDirectory("logiswitch_v036_test").toFile()
        try {
            val legacyTrace = java.io.File(dir, "logiswitch_trace.log")
            legacyTrace.writeText("[14:07:24.000][BLE] legacy v0.3.4 line without version header\n")
            DiagnosticLogBus.resetInMemoryForTest()
            DiagnosticLogBus.initWithDirectory(dir, "v0.3.6(9)")
            assertFalse(DiagnosticLogBus.fullLogText().contains("legacy v0.3.4"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
