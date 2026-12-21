package kr.logiswitch.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidppEngineTest {

    // -------------------------------------------------------------------------
    // Fake in-memory transport for deterministic protocol testing
    // -------------------------------------------------------------------------
    private class FakeTransport(
        override val transportName: String = "FakeTransport",
        override val preferredReportType: ReportType = ReportType.LONG,
        private val responder: (HidppPacket) -> List<Result<HidppPacket?>>
    ) : HidppTransport {
        val sentPackets = mutableListOf<HidppPacket>()
        private val queue = ArrayDeque<Result<HidppPacket?>>()

        override fun send(packet: HidppPacket): Result<Unit> {
            sentPackets += packet
            queue.addAll(responder(packet))
            return Result.success(Unit)
        }

        override fun receive(timeoutMs: Long): Result<HidppPacket?> {
            return if (queue.isEmpty()) Result.success(null) else queue.removeFirst()
        }
    }

    // -------------------------------------------------------------------------
    // 1. Packet encode / decode tests
    // -------------------------------------------------------------------------
    @Test
    fun shortPacketEncodeDecodeRoundTrip() {
        val pkt = HidppPacket.short(
            deviceIndex = 0xFF,
            featureIndex = 0x00,
            functionId = 0x00,
            payload = byteArrayOf(0x18, 0x14, 0x00),
            softwareId = 0x0A
        )
        val bytes = pkt.toBytes()
        assertEquals(7, bytes.size)
        assertArrayEquals(
            byteArrayOf(0x10, 0xFF.toByte(), 0x00, 0x0A, 0x18, 0x14, 0x00),
            bytes
        )

        val decoded = HidppPacket.decode(bytes).getOrThrow()
        assertEquals(ReportType.SHORT, decoded.reportType)
        assertEquals(0xFF, decoded.deviceIndex)
        assertEquals(0x00, decoded.featureIndex)
        assertEquals(0x00, decoded.functionId)
        assertEquals(0x0A, decoded.softwareId)
        assertArrayEquals(byteArrayOf(0x18, 0x14, 0x00), decoded.payload)
    }

    @Test
    fun longPacketEncodeDecodeAndWithoutReportId() {
        val pkt = HidppPacket.long(
            deviceIndex = 0x02,
            featureIndex = 0x09,
            functionId = 0x01,
            payload = byteArrayOf(0x02),
            softwareId = 0x0B
        )
        val bytes = pkt.toBytes()
        assertEquals(20, bytes.size)
        assertEquals(0x11.toByte(), bytes[0])
        assertEquals(0x02.toByte(), bytes[1])
        assertEquals(0x09.toByte(), bytes[2])
        assertEquals(0x1B.toByte(), bytes[3])
        assertEquals(0x02.toByte(), bytes[4])
        for (i in 5 until 20) assertEquals(0x00.toByte(), bytes[i])

        val withoutId = pkt.toBytesWithoutReportId()
        assertEquals(19, withoutId.size)
        val decoded = HidppPacket.decodeWithoutReportId(ReportType.LONG, withoutId).getOrThrow()
        assertEquals(pkt, decoded)
    }

    @Test
    fun parseHidpp20ErrorPacket() {
        val raw = byteArrayOf(
            0x10,
            0xFF.toByte(),
            0xFF.toByte(), // HID++ 2.0 error marker
            0x09,          // original feature index
            0x1A,          // original func=1, sw=0xA
            0x03,          // OUT_OF_RANGE
            0x00
        )
        val pkt = HidppPacket.decode(raw).getOrThrow()
        assertTrue(pkt.isHidpp20Error())
        val err = pkt.parseHidpp20Error()
        assertNotNull(err)
        assertEquals(0x09, err!!.originalFeatureIndex)
        assertEquals(0x01, err.originalFunctionId)
        assertEquals(0x0A, err.originalSoftwareId)
        assertEquals(HidppErrorCode.OUT_OF_RANGE, err.errorCode)
    }

    @Test
    fun parseHidpp10ReceiverErrorPacket() {
        val raw = byteArrayOf(
            0x10,
            0x03,
            0x8F.toByte(), // HID++ 1.0 error marker
            0x00,
            0x1A,
            0x08,          // UNKNOWN_DEVICE
            0x00
        )
        val pkt = HidppPacket.decode(raw).getOrThrow()
        assertTrue(pkt.isHidpp10Error())
        val err = pkt.parseHidpp10Error()
        assertNotNull(err)
        assertEquals(Hidpp10ErrorCode.UNKNOWN_DEVICE, err!!.errorCode)
    }

    @Test
    fun decodeRejectsInvalidReportIdOrShortBuffer() {
        assertTrue(HidppPacket.decode(byteArrayOf()).isFailure)
        assertTrue(HidppPacket.decode(byteArrayOf(0x12, 0x01, 0x00, 0x0A, 0x00, 0x00, 0x00)).isFailure)
        assertTrue(HidppPacket.decode(byteArrayOf(0x10, 0x01, 0x00)).isFailure)
    }

    // -------------------------------------------------------------------------
    // 2. Root feature resolution, caching, and unsolicited packet skipping
    // -------------------------------------------------------------------------
    @Test
    fun resolveFeaturesDynamicallyAndCache() {
        val transport = FakeTransport(preferredReportType = ReportType.SHORT) { req ->
            if (req.featureIndex == 0x00 && req.functionId == 0x00) {
                val fid = ((req.payload[0].toInt() and 0xFF) shl 8) or (req.payload[1].toInt() and 0xFF)
                val (idx, ver) = when (fid) {
                    HidppFeatureId.CHANGE_HOST -> 0x09 to 0x01
                    HidppFeatureId.HOSTS_INFO -> 0x0A to 0x02
                    HidppFeatureId.REPROG_CONTROLS_V4 -> 0x0D to 0x04
                    HidppFeatureId.DEVICE_NAME -> 0x03 to 0x00
                    else -> 0x00 to 0x00
                }
                // Inject an unsolicited notification before the real response to verify skipping
                val unsolicited = HidppPacket.short(0xFF, 0x05, 0x00, byteArrayOf(0x01, 0x02, 0x03), softwareId = 0x00)
                val reply = HidppPacket.short(req.deviceIndex, 0x00, 0x00, byteArrayOf(idx.toByte(), 0x00, ver.toByte()), req.softwareId)
                listOf(Result.success(unsolicited), Result.success(reply))
            } else {
                emptyList()
            }
        }

        val session = HidppSession(transport, deviceIndex = 0xFF)
        val ch = session.resolveFeature(HidppFeatureId.CHANGE_HOST).getOrThrow()
        assertTrue(ch.isSupported)
        assertEquals(0x09, ch.featureIndex)
        assertEquals(0x01, ch.featureVersion)

        // Second call should hit cache without sending another packet
        val countBefore = transport.sentPackets.size
        val chCached = session.resolveFeature(HidppFeatureId.CHANGE_HOST).getOrThrow()
        assertEquals(ch, chCached)
        assertEquals(countBefore, transport.sentPackets.size)

        assertEquals(0x0A, session.resolveFeature(HidppFeatureId.HOSTS_INFO).getOrThrow().featureIndex)
        assertEquals(0x0D, session.resolveFeature(HidppFeatureId.REPROG_CONTROLS_V4).getOrThrow().featureIndex)
        assertEquals(0x03, session.resolveFeature(HidppFeatureId.DEVICE_NAME).getOrThrow().featureIndex)
        assertFalse(session.resolveFeature(0x9999).getOrThrow().isSupported)
    }

    // -------------------------------------------------------------------------
    // 3. CHANGE_HOST (0x1814) getHostInfo & setCurrentHost
    // -------------------------------------------------------------------------
    @Test
    fun changeHostGetInfoAndSetCurrentHostWithDisconnect() {
        val transport = FakeTransport(preferredReportType = ReportType.LONG) { req ->
            when {
                req.featureIndex == 0x00 && req.functionId == 0x00 -> {
                    listOf(Result.success(HidppPacket.long(req.deviceIndex, 0x00, 0x00, byteArrayOf(0x09, 0x00, 0x01), req.softwareId)))
                }
                req.featureIndex == 0x09 && req.functionId == 0x00 -> {
                    // 3 hosts, currently on host index 1 (Host 2), enhanced supported
                    listOf(Result.success(HidppPacket.long(req.deviceIndex, 0x09, 0x00, byteArrayOf(0x03, 0x01, 0x01), req.softwareId)))
                }
                req.featureIndex == 0x09 && req.functionId == 0x01 -> {
                    // Simulate device immediately disconnecting upon switching host (timeout/null)
                    listOf(Result.success(null))
                }
                else -> emptyList()
            }
        }

        val session = HidppSession(transport, deviceIndex = 0xFF)
        val info = session.getHostInfo().getOrThrow()
        assertEquals(3, info.hostCount)
        assertEquals(1, info.currentHostIndex)
        assertEquals(2, info.currentHostDisplayNumber)
        assertTrue(info.enhancedHostSwitchSupported)

        val outcome = session.setCurrentHost(hostIndex = 0)
        assertTrue(outcome is HostSwitchOutcome.Switched)
        val switched = outcome as HostSwitchOutcome.Switched
        assertEquals(0, switched.targetHostIndex)
        assertFalse(switched.ackReceived)

        val setCmd = transport.sentPackets.last()
        assertEquals(0x09, setCmd.featureIndex)
        assertEquals(0x01, setCmd.functionId)
        assertEquals(0x00.toByte(), setCmd.payload[0])
    }

    @Test
    fun changeHostSetCurrentReturnsFailureOnHidppError() {
        val transport = FakeTransport(preferredReportType = ReportType.SHORT) { req ->
            when {
                req.featureIndex == 0x00 && req.functionId == 0x00 -> {
                    listOf(Result.success(HidppPacket.short(req.deviceIndex, 0x00, 0x00, byteArrayOf(0x09, 0x00, 0x01), req.softwareId)))
                }
                req.featureIndex == 0x09 && req.functionId == 0x01 -> {
                    val errRaw = byteArrayOf(
                        0x10, req.deviceIndex.toByte(), 0xFF.toByte(),
                        0x09, ((0x01 shl 4) or req.softwareId).toByte(),
                        HidppErrorCode.OUT_OF_RANGE.code.toByte(), 0x00
                    )
                    listOf(Result.success(HidppPacket.decode(errRaw).getOrThrow()))
                }
                else -> emptyList()
            }
        }

        val session = HidppSession(transport, deviceIndex = 0x01)
        val outcome = session.setCurrentHost(2)
        assertTrue(outcome is HostSwitchOutcome.Failed)
        assertEquals(HidppErrorCode.OUT_OF_RANGE, (outcome as HostSwitchOutcome.Failed).errorCode)
    }

    // -------------------------------------------------------------------------
    // 4. DEVICE_NAME (0x0005) multi-chunk UTF-8 reassembly & device kind
    // -------------------------------------------------------------------------
    @Test
    fun readDeviceNameReassemblesMultiChunkUtf8() {
        val fullName = "MX Master 4 for Business".toByteArray()
        val transport = FakeTransport(preferredReportType = ReportType.LONG) { req ->
            when {
                req.featureIndex == 0x00 && req.functionId == 0x00 -> {
                    listOf(Result.success(HidppPacket.long(req.deviceIndex, 0x00, 0x00, byteArrayOf(0x04, 0x00, 0x00), req.softwareId)))
                }
                req.featureIndex == 0x04 && req.functionId == 0x00 -> {
                    listOf(Result.success(HidppPacket.long(req.deviceIndex, 0x04, 0x00, byteArrayOf(fullName.size.toByte()), req.softwareId)))
                }
                req.featureIndex == 0x04 && req.functionId == 0x01 -> {
                    val offset = req.payload[0].toInt() and 0xFF
                    val end = minOf(offset + 16, fullName.size)
                    val chunk = fullName.copyOfRange(offset, end)
                    listOf(Result.success(HidppPacket.long(req.deviceIndex, 0x04, 0x01, chunk, req.softwareId)))
                }
                req.featureIndex == 0x04 && req.functionId == 0x02 -> {
                    listOf(Result.success(HidppPacket.long(req.deviceIndex, 0x04, 0x02, byteArrayOf(0x03), req.softwareId)))
                }
                else -> emptyList()
            }
        }

        val session = HidppSession(transport, deviceIndex = 0x01)
        assertEquals("MX Master 4 for Business", session.readDeviceName().getOrThrow())
        assertEquals(LogiDeviceKind.MOUSE, session.readDeviceKind().getOrThrow())
    }

    // -------------------------------------------------------------------------
    // 5. HOSTS_INFO (0x1815) & REPROG_CONTROLS_V4 (0x1B04) packet builders
    // -------------------------------------------------------------------------
    @Test
    fun hostsInfoAndReprogControlsV4Packets() {
        val hostsReq = HidppCommands.hostsInfoGetFriendlyName(0xFF, 0x0A, hostIndex = 1, byteIndex = 0)
        assertEquals(0x0A, hostsReq.featureIndex)
        assertEquals(0x03, hostsReq.functionId)
        assertEquals(1.toByte(), hostsReq.payload[0])

        val reprogReq = HidppCommands.reprogV4SetCidReporting(
            deviceIndex = 0xFF,
            featureIndex = 0x0D,
            cid = 0x00C3, // Gesture button CID
            flags = 0x03,
            remapCid = 0x0056
        )
        assertEquals(ReportType.LONG, reprogReq.reportType)
        assertEquals(0x00.toByte(), reprogReq.payload[0])
        assertEquals(0xC3.toByte(), reprogReq.payload[1])
        assertEquals(0x03.toByte(), reprogReq.payload[2])
        assertEquals(0x00.toByte(), reprogReq.payload[3])
        assertEquals(0x56.toByte(), reprogReq.payload[4])
    }

    // -------------------------------------------------------------------------
    // 6. MultiDeviceGroupSwitcher batch & partial failure tests
    // -------------------------------------------------------------------------
    @Test
    fun groupSwitcherHandlesAllSuccessAndPartialFailure() {
        fun makeSuccessSession(devIdx: Int): Result<HidppSession> {
            val t = FakeTransport(preferredReportType = ReportType.LONG) { req ->
                when {
                    req.featureIndex == 0x00 && req.functionId == 0x00 ->
                        listOf(Result.success(HidppPacket.long(devIdx, 0x00, 0x00, byteArrayOf(0x09, 0x00, 0x01), req.softwareId)))
                    req.featureIndex == 0x09 && req.functionId == 0x01 ->
                        listOf(Result.success(HidppPacket.long(devIdx, 0x09, 0x01, byteArrayOf(req.payload[0]), req.softwareId)))
                    else -> emptyList()
                }
            }
            return Result.success(HidppSession(t, deviceIndex = devIdx))
        }

        val switcher = MultiDeviceGroupSwitcher()

        // Case A: Mouse + Keyboard both succeed
        val allGoodReport = switcher.switchGroup(
            targets = listOf(
                GroupDeviceTarget("mx4", "MX Master 4", 0x01) { makeSuccessSession(0x01) },
                GroupDeviceTarget("mxk", "MX Keys", 0x02) { makeSuccessSession(0x02) }
            ),
            targetHostIndex = 2
        )
        assertTrue(allGoodReport.allSucceeded)
        assertEquals(2, allGoodReport.successCount)
        assertEquals(0, allGoodReport.failureCount)
        assertEquals(3, allGoodReport.targetHostDisplayNumber)

        // Case B: Mouse succeeds, Keyboard fails to connect
        val partialReport = switcher.switchGroup(
            targets = listOf(
                GroupDeviceTarget("mx4", "MX Master 4", 0x01) { makeSuccessSession(0x01) },
                GroupDeviceTarget("mxk", "MX Keys", 0x02) { Result.failure(IllegalStateException("BLE disconnected")) }
            ),
            targetHostIndex = 0
        )
        assertFalse(partialReport.allSucceeded)
        assertEquals(1, partialReport.successCount)
        assertEquals(1, partialReport.failureCount)
        assertTrue(partialReport.results[0].success)
        assertFalse(partialReport.results[1].success)
        assertTrue(partialReport.results[1].message.contains("BLE disconnected"))

        // Case C: Invalid host index
        val invalidReport = switcher.switchGroup(
            targets = listOf(GroupDeviceTarget("mx4", "MX Master 4", 0x01) { makeSuccessSession(0x01) }),
            targetHostIndex = 5
        )
        assertFalse(invalidReport.allSucceeded)
        assertEquals(1, invalidReport.failureCount)
    }
}
