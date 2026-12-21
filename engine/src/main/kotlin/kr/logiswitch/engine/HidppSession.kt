package kr.logiswitch.engine

/**
 * Low-level transport abstraction implemented by BLE GATT or USB HID Host drivers.
 */
interface HidppTransport {
    val transportName: String

    /**
     * Preferred report type for outgoing requests on this transport (e.g. LONG for BLE/Bolt, SHORT or LONG for Unifying).
     */
    val preferredReportType: ReportType
        get() = ReportType.LONG

    /**
     * Sends a request packet and reads responses until a matching response arrives or timeout expires.
     * Implementations may return multiple queued packets via [readNext] or implement [transceive] directly.
     */
    fun send(packet: HidppPacket): Result<Unit>

    /**
     * Reads the next incoming HID++ packet within [timeoutMs], or returns null on timeout.
     */
    fun receive(timeoutMs: Long): Result<HidppPacket?>
}

/**
 * Result of executing CHANGE_HOST (0x1814) setCurrentHost.
 */
sealed class HostSwitchOutcome {
    data class Switched(
        val targetHostIndex: Int,
        val ackReceived: Boolean,
        val detail: String
    ) : HostSwitchOutcome()

    data class Failed(
        val targetHostIndex: Int,
        val reason: String,
        val errorCode: HidppErrorCode? = null
    ) : HostSwitchOutcome()
}

/**
 * High-level HID++ 2.0 session for a single device (direct BLE or specific Bolt/Unifying receiver slot).
 */
class HidppSession(
    private val transport: HidppTransport,
    val deviceIndex: Int = HidppPacket.DIRECT_DEVICE_INDEX,
    private val softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID,
    private val defaultTimeoutMs: Long = 1500L
) {
    private val featureIndexCache = mutableMapOf<Int, FeatureResolution>()

    fun clearCache() {
        featureIndexCache.clear()
    }

    /**
     * Sends a request and waits for the matching reply (skipping unsolicited HID++ notifications).
     */
    fun request(
        packet: HidppPacket,
        timeoutMs: Long = defaultTimeoutMs,
        maxSkippedPackets: Int = 12
    ): Result<HidppPacket> {
        val sendResult = transport.send(packet)
        if (sendResult.isFailure) {
            return Result.failure(sendResult.exceptionOrNull() ?: IllegalStateException("Send failed"))
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        var skipped = 0
        while (skipped <= maxSkippedPackets) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val rx = transport.receive(remaining)
            if (rx.isFailure) {
                return Result.failure(rx.exceptionOrNull() ?: IllegalStateException("Receive failed"))
            }
            val reply = rx.getOrNull() ?: return Result.failure(
                HidppTimeoutException(
                    "Timed out waiting for reply to feat=0x%02X func=0x%X on dev=0x%02X".format(
                        packet.featureIndex, packet.functionId, packet.deviceIndex
                    )
                )
            )

            // Check HID++ 2.0 error matching our request
            if (reply.deviceIndex == packet.deviceIndex && reply.isHidpp20Error()) {
                val err = reply.parseHidpp20Error()
                if (err != null &&
                    err.originalFeatureIndex == packet.featureIndex &&
                    err.originalFunctionId == packet.functionId &&
                    err.originalSoftwareId == packet.softwareId
                ) {
                    return Result.failure(HidppProtocolException(err.toString(), err.errorCode))
                }
            }

            // Check HID++ 1.0 receiver error (e.g. offline/unknown slot)
            if (reply.deviceIndex == packet.deviceIndex && reply.isHidpp10Error()) {
                val err10 = reply.parseHidpp10Error()
                if (err10 != null) {
                    return Result.failure(HidppProtocolException(err10.toString(), null))
                }
            }

            // Normal matching response
            if (reply.deviceIndex == packet.deviceIndex &&
                reply.featureIndex == packet.featureIndex &&
                reply.functionId == packet.functionId &&
                reply.softwareId == packet.softwareId
            ) {
                return Result.success(reply)
            }

            // Otherwise unsolicited notification or another device's packet -> skip
            skipped++
            if (System.currentTimeMillis() >= deadline) {
                break
            }
        }

        return Result.failure(
            HidppTimeoutException("No matching response after skipping $skipped packets")
        )
    }

    /**
     * Pings the device via Root (0x0000) function 0x01.
     */
    fun ping(pingData: Byte = 0x5A, timeoutMs: Long = defaultTimeoutMs): Result<ProtocolVersionInfo> {
        val req = HidppCommands.rootPing(deviceIndex, pingData, transport.preferredReportType, softwareId)
        return request(req, timeoutMs).map { HidppCommands.parseRootPing(it) }
    }

    /**
     * Dynamically resolves a 16-bit HID++ 2.0 feature ID to its runtime 8-bit feature index via Root (0x0000).
     */
    fun resolveFeature(featureId: Int, useCache: Boolean = true): Result<FeatureResolution> {
        if (useCache) {
            featureIndexCache[featureId]?.let { return Result.success(it) }
        }
        val req = HidppCommands.rootGetFeature(deviceIndex, featureId, transport.preferredReportType, softwareId)
        return request(req).map { resp ->
            val resolved = HidppCommands.parseRootGetFeature(resp)
            featureIndexCache[featureId] = resolved
            resolved
        }
    }

    /**
     * Reads the device's UTF-8 name via DEVICE_NAME (0x0005).
     */
    fun readDeviceName(): Result<String> {
        val feat = resolveFeature(HidppFeatureId.DEVICE_NAME).getOrElse { return Result.failure(it) }
        if (!feat.isSupported) {
            return Result.failure(HidppUnsupportedFeatureException(HidppFeatureId.DEVICE_NAME))
        }
        val countResp = request(
            HidppCommands.deviceNameGetCount(deviceIndex, feat.featureIndex, transport.preferredReportType, softwareId)
        ).getOrElse { return Result.failure(it) }
        val totalLen = HidppCommands.parseDeviceNameCount(countResp)
        if (totalLen == 0) return Result.success("")

        val collected = ByteArray(totalLen)
        var offset = 0
        var guard = 0
        while (offset < totalLen && guard < 32) {
            guard++
            val chunkResp = request(
                HidppCommands.deviceNameGetChunk(deviceIndex, feat.featureIndex, offset, transport.preferredReportType, softwareId)
            ).getOrElse { return Result.failure(it) }
            val chunk = chunkResp.payload
            val copyLen = minOf(chunk.size, totalLen - offset)
            if (copyLen <= 0) break
            chunk.copyInto(collected, destinationOffset = offset, startIndex = 0, endIndex = copyLen)
            offset += copyLen
        }
        return Result.success(collected.decodeToString().trimEnd('\u0000'))
    }

    /**
     * Reads the device kind via DEVICE_NAME (0x0005) function 0x02.
     */
    fun readDeviceKind(): Result<LogiDeviceKind> {
        val feat = resolveFeature(HidppFeatureId.DEVICE_NAME).getOrElse { return Result.failure(it) }
        if (!feat.isSupported) {
            return Result.failure(HidppUnsupportedFeatureException(HidppFeatureId.DEVICE_NAME))
        }
        return request(
            HidppCommands.deviceNameGetType(deviceIndex, feat.featureIndex, transport.preferredReportType, softwareId)
        ).map { HidppCommands.parseDeviceType(it) }
    }

    /**
     * Queries HOSTS_INFO (0x1815) getFeatureInfo().
     */
    fun getHostsInfo(): Result<HostsInfoSummary> {
        val feat = resolveFeature(HidppFeatureId.HOSTS_INFO).getOrElse { return Result.failure(it) }
        if (!feat.isSupported) {
            return Result.failure(HidppUnsupportedFeatureException(HidppFeatureId.HOSTS_INFO))
        }
        return request(
            HidppCommands.hostsInfoGetFeatureInfo(deviceIndex, feat.featureIndex, transport.preferredReportType, softwareId)
        ).map { HidppCommands.parseHostsInfoFeatureInfo(it) }
    }

    /**
     * Dynamically enumerates all controls exposed by REPROG_CONTROLS_V4 (0x1B04).
     * Returns Pair(featureIndex, controlsList).
     */
    fun enumerateReprogControls(): Result<Pair<Int, List<ReprogControlInfo>>> {
        val feat = resolveFeature(HidppFeatureId.REPROG_CONTROLS_V4).getOrElse { return Result.failure(it) }
        if (!feat.isSupported) {
            return Result.failure(HidppUnsupportedFeatureException(HidppFeatureId.REPROG_CONTROLS_V4))
        }
        val countResp = request(
            HidppCommands.reprogV4GetCount(deviceIndex, feat.featureIndex, transport.preferredReportType, softwareId)
        ).getOrElse { return Result.failure(it) }
        val count = HidppCommands.parseReprogV4Count(countResp).coerceIn(0, 64)
        val controls = mutableListOf<ReprogControlInfo>()
        for (idx in 0 until count) {
            val infoResp = request(
                HidppCommands.reprogV4GetCidInfo(deviceIndex, feat.featureIndex, idx, transport.preferredReportType, softwareId)
            ).getOrNull() ?: continue
            controls += HidppCommands.parseReprogV4CidInfo(infoResp)
        }
        return Result.success(feat.featureIndex to controls)
    }

    /**
     * Safely enables or disables HID++ 0x1B04 diversion for [cid].
     * Rejects primary left/right clicks (0x0050 / 0x0051).
     */
    fun setCidDivert(reprogFeatureIndex: Int, cid: Int, divert: Boolean): Result<Unit> {
        if (ReprogControlInfo.isProtectedPrimaryClick(cid)) {
            return Result.failure(
                IllegalArgumentException("좌클릭(0x0050)/우클릭(0x0051)은 divert할 수 없습니다.")
            )
        }
        val req = HidppCommands.reprogV4SetCidDivert(
            deviceIndex = deviceIndex,
            featureIndex = reprogFeatureIndex,
            cid = cid,
            divert = divert,
            reportType = transport.preferredReportType,
            softwareId = softwareId
        )
        return request(req).map { Unit }
    }

    /**
     * Queries CHANGE_HOST (0x1814) getHostInfo().
     */
    fun getHostInfo(): Result<ChangeHostInfo> {
        val feat = resolveFeature(HidppFeatureId.CHANGE_HOST).getOrElse { return Result.failure(it) }
        if (!feat.isSupported) {
            return Result.failure(HidppUnsupportedFeatureException(HidppFeatureId.CHANGE_HOST))
        }
        return request(
            HidppCommands.changeHostGetInfo(deviceIndex, feat.featureIndex, transport.preferredReportType, softwareId)
        ).map { HidppCommands.parseChangeHostInfo(it) }
    }

    /**
     * Switches the device to Easy-Switch channel [hostIndex] (0 = Host 1, 1 = Host 2, 2 = Host 3).
     *
     * Note: When a Logitech device switches host, it immediately drops its active radio connection
     * to the current host. Therefore, after a successful packet write, a timeout or disconnect
     * waiting for ACK is treated as a successful switch (`ackReceived = false`).
     */
    fun setCurrentHost(hostIndex: Int, ackTimeoutMs: Long = 500L): HostSwitchOutcome {
        if (hostIndex !in 0..2) {
            return HostSwitchOutcome.Failed(hostIndex, "유효하지 않은 호스트 인덱스: $hostIndex (0~2만 허용)")
        }

        val feat = resolveFeature(HidppFeatureId.CHANGE_HOST).getOrElse { err ->
            return HostSwitchOutcome.Failed(
                hostIndex,
                "CHANGE_HOST(0x1814) Feature 조회 실패: ${err.message}",
                (err as? HidppProtocolException)?.errorCode
            )
        }
        if (!feat.isSupported) {
            return HostSwitchOutcome.Failed(
                hostIndex,
                "이 기기는 CHANGE_HOST(0x1814) 기능을 지원하지 않습니다.",
                HidppErrorCode.UNSUPPORTED
            )
        }

        val cmd = HidppCommands.changeHostSetCurrent(
            deviceIndex = deviceIndex,
            featureIndex = feat.featureIndex,
            hostIndex = hostIndex,
            reportType = transport.preferredReportType,
            softwareId = softwareId
        )

        val sendResult = transport.send(cmd)
        if (sendResult.isFailure) {
            return HostSwitchOutcome.Failed(
                hostIndex,
                "호스트 전환 패킷 전송 실패: ${sendResult.exceptionOrNull()?.message}"
            )
        }

        // Wait briefly for an explicit ACK or error; timeout/disconnect is expected on host switch.
        val rx = transport.receive(ackTimeoutMs)
        if (rx.isFailure) {
            return HostSwitchOutcome.Switched(
                targetHostIndex = hostIndex,
                ackReceived = false,
                detail = "전환 명령 전송 완료 (기기가 새 호스트로 전환되며 연결 종료됨)"
            )
        }
        val reply = rx.getOrNull()
        if (reply == null) {
            return HostSwitchOutcome.Switched(
                targetHostIndex = hostIndex,
                ackReceived = false,
                detail = "전환 명령 전송 완료 (즉시 호스트 전환으로 응답 없음)"
            )
        }
        if (reply.deviceIndex == deviceIndex && reply.isHidpp20Error()) {
            val err = reply.parseHidpp20Error()
            return HostSwitchOutcome.Failed(
                targetHostIndex = hostIndex,
                reason = err?.toString() ?: "HID++ 2.0 Error",
                errorCode = err?.errorCode
            )
        }
        if (reply.deviceIndex == deviceIndex && reply.isHidpp10Error()) {
            val err10 = reply.parseHidpp10Error()
            return HostSwitchOutcome.Failed(
                targetHostIndex = hostIndex,
                reason = err10?.toString() ?: "HID++ 1.0 Error"
            )
        }

        return HostSwitchOutcome.Switched(
            targetHostIndex = hostIndex,
            ackReceived = true,
            detail = "전환 명령 ACK 수신 완료"
        )
    }
}

class HidppTimeoutException(message: String) : RuntimeException(message)

class HidppUnsupportedFeatureException(val featureId: Int) :
    RuntimeException("Feature 0x%04X is not supported by this device".format(featureId))

class HidppProtocolException(
    message: String,
    val errorCode: HidppErrorCode?
) : RuntimeException(message)
