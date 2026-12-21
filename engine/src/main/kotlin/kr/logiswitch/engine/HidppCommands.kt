package kr.logiswitch.engine

/**
 * Packet builders and response parsers for core HID++ 2.0 features:
 * - Root (0x0000)
 * - Device Name & Type (0x0005)
 * - Change Host (0x1814)
 * - Hosts Info (0x1815)
 * - Reprogrammable Controls v4 (0x1B04)
 */
object HidppCommands {

    // -------------------------------------------------------------------------
    // 0x0000: IRoot
    // -------------------------------------------------------------------------
    fun rootGetFeature(
        deviceIndex: Int,
        featureId: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(featureId in 0..0xFFFF) { "featureId out of 16-bit range: $featureId" }
        val payload = byteArrayOf(
            ((featureId ushr 8) and 0xFF).toByte(),
            (featureId and 0xFF).toByte(),
            0x00
        )
        return HidppPacket(reportType, deviceIndex, 0x00, 0x00, softwareId, payload)
    }

    fun parseRootGetFeature(response: HidppPacket): FeatureResolution {
        val p = response.payload
        val index = if (p.isNotEmpty()) p[0].toInt() and 0xFF else 0
        val typeFlags = if (p.size > 1) p[1].toInt() and 0xFF else 0
        val version = if (p.size > 2) p[2].toInt() and 0xFF else 0
        return FeatureResolution(
            featureIndex = index,
            featureTypeFlags = typeFlags,
            featureVersion = version
        )
    }

    fun rootPing(
        deviceIndex: Int,
        pingData: Byte = 0x5A,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        val payload = byteArrayOf(0x00, 0x00, pingData)
        return HidppPacket(reportType, deviceIndex, 0x00, 0x01, softwareId, payload)
    }

    fun parseRootPing(response: HidppPacket): ProtocolVersionInfo {
        val p = response.payload
        val major = if (p.isNotEmpty()) p[0].toInt() and 0xFF else 0
        val minor = if (p.size > 1) p[1].toInt() and 0xFF else 0
        val echoed = if (p.size > 2) p[2] else 0x00
        return ProtocolVersionInfo(major, minor, echoed)
    }

    // -------------------------------------------------------------------------
    // 0x0005: DEVICE_NAME
    // -------------------------------------------------------------------------
    fun deviceNameGetCount(
        deviceIndex: Int,
        featureIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket = HidppPacket(reportType, deviceIndex, featureIndex, 0x00, softwareId)

    fun parseDeviceNameCount(response: HidppPacket): Int {
        return if (response.payload.isNotEmpty()) response.payload[0].toInt() and 0xFF else 0
    }

    fun deviceNameGetChunk(
        deviceIndex: Int,
        featureIndex: Int,
        charIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(charIndex in 0..0xFF) { "charIndex out of range: $charIndex" }
        return HidppPacket(reportType, deviceIndex, featureIndex, 0x01, softwareId, byteArrayOf(charIndex.toByte()))
    }

    fun deviceNameGetType(
        deviceIndex: Int,
        featureIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket = HidppPacket(reportType, deviceIndex, featureIndex, 0x02, softwareId)

    fun parseDeviceType(response: HidppPacket): LogiDeviceKind {
        val code = if (response.payload.isNotEmpty()) response.payload[0].toInt() and 0xFF else -1
        return LogiDeviceKind.fromCode(code)
    }

    // -------------------------------------------------------------------------
    // 0x1814: CHANGE_HOST
    // -------------------------------------------------------------------------
    fun changeHostGetInfo(
        deviceIndex: Int,
        featureIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket = HidppPacket(reportType, deviceIndex, featureIndex, 0x00, softwareId)

    fun parseChangeHostInfo(response: HidppPacket): ChangeHostInfo {
        val p = response.payload
        val hostCount = if (p.isNotEmpty()) p[0].toInt() and 0xFF else 0
        val currentHost = if (p.size > 1) p[1].toInt() and 0xFF else 0
        val flags = if (p.size > 2) p[2].toInt() and 0xFF else 0
        return ChangeHostInfo(
            hostCount = hostCount,
            currentHostIndex = currentHost,
            enhancedHostSwitchSupported = (flags and 0x01) != 0
        )
    }

    /**
     * Builds CHANGE_HOST (0x1814) setCurrentHost command.
     * @param hostIndex 0-based Easy-Switch channel index: 0 = Host 1, 1 = Host 2, 2 = Host 3.
     */
    fun changeHostSetCurrent(
        deviceIndex: Int,
        featureIndex: Int,
        hostIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(hostIndex in 0..2) { "hostIndex must be 0, 1, or 2 (Easy-Switch 1..3), got $hostIndex" }
        return HidppPacket(
            reportType = reportType,
            deviceIndex = deviceIndex,
            featureIndex = featureIndex,
            functionId = 0x01,
            softwareId = softwareId,
            payload = byteArrayOf(hostIndex.toByte())
        )
    }

    // -------------------------------------------------------------------------
    // 0x1815: HOSTS_INFO
    // -------------------------------------------------------------------------
    fun hostsInfoGetFeatureInfo(
        deviceIndex: Int,
        featureIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket = HidppPacket(reportType, deviceIndex, featureIndex, 0x00, softwareId)

    fun parseHostsInfoFeatureInfo(response: HidppPacket): HostsInfoSummary {
        val p = response.payload
        // HID++ 2.0 0x1815 getFeatureInfo (fn 0):
        // param[0] = capabilityFlags, param[1] = reserved/maxHostInfo, param[2] = numHosts, param[3] = currentHost (0-based)
        val capabilityFlags = if (p.isNotEmpty()) p[0].toInt() and 0xFF else 0
        val numHosts = if (p.size > 2) p[2].toInt() and 0xFF else 0
        val currentHost = if (p.size > 3) p[3].toInt() and 0xFF else 0
        return HostsInfoSummary(
            capabilityFlags = capabilityFlags,
            hostCount = numHosts,
            currentHostIndex = currentHost
        )
    }

    fun hostsInfoGetFriendlyName(
        deviceIndex: Int,
        featureIndex: Int,
        hostIndex: Int,
        byteIndex: Int = 0,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(hostIndex in 0..7) { "hostIndex out of range: $hostIndex" }
        require(byteIndex in 0..0xFF) { "byteIndex out of range: $byteIndex" }
        return HidppPacket(
            reportType = reportType,
            deviceIndex = deviceIndex,
            featureIndex = featureIndex,
            functionId = 0x03,
            softwareId = softwareId,
            payload = byteArrayOf(hostIndex.toByte(), byteIndex.toByte())
        )
    }

    // -------------------------------------------------------------------------
    // 0x1B04: REPROG_CONTROLS_V4
    // -------------------------------------------------------------------------
    fun reprogV4GetCount(
        deviceIndex: Int,
        featureIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket = HidppPacket(reportType, deviceIndex, featureIndex, 0x00, softwareId)

    fun parseReprogV4Count(response: HidppPacket): Int {
        return if (response.payload.isNotEmpty()) response.payload[0].toInt() and 0xFF else 0
    }

    fun reprogV4GetCidInfo(
        deviceIndex: Int,
        featureIndex: Int,
        controlIndex: Int,
        reportType: ReportType = ReportType.SHORT,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(controlIndex in 0..0xFF) { "controlIndex out of range: $controlIndex" }
        return HidppPacket(
            reportType = reportType,
            deviceIndex = deviceIndex,
            featureIndex = featureIndex,
            functionId = 0x01,
            softwareId = softwareId,
            payload = byteArrayOf(controlIndex.toByte())
        )
    }

    fun reprogV4SetCidReporting(
        deviceIndex: Int,
        featureIndex: Int,
        cid: Int,
        flags: Int,
        remapCid: Int = 0,
        reportType: ReportType = ReportType.LONG,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(cid in 0..0xFFFF) { "cid out of range: $cid" }
        require(remapCid in 0..0xFFFF) { "remapCid out of range: $remapCid" }
        val payload = byteArrayOf(
            ((cid ushr 8) and 0xFF).toByte(),
            (cid and 0xFF).toByte(),
            (flags and 0xFF).toByte(),
            ((remapCid ushr 8) and 0xFF).toByte(),
            (remapCid and 0xFF).toByte()
        )
        return HidppPacket(reportType, deviceIndex, featureIndex, 0x03, softwareId, payload)
    }

    /**
     * Safely enables or disables HID++ 0x1B04 button diversion (divert bit 0 + dvalid bit 1).
     * Hard safety guard: NEVER allows diverting primary Left Click (0x0050) or Right Click (0x0051).
     */
    fun reprogV4SetCidDivert(
        deviceIndex: Int,
        featureIndex: Int,
        cid: Int,
        divert: Boolean,
        reportType: ReportType = ReportType.LONG,
        softwareId: Int = HidppPacket.DEFAULT_SOFTWARE_ID
    ): HidppPacket {
        require(!ReprogControlInfo.isProtectedPrimaryClick(cid)) {
            "안전 차단: 좌클릭(0x0050)과 우클릭(0x0051)은 어떠한 경우에도 divert할 수 없습니다 (cid=0x%04X)".format(cid)
        }
        // flags: bit 0 = divert (1=on, 0=off), bit 1 = dvalid (1=apply divert bit)
        val flags = if (divert) 0x03 else 0x02
        return reprogV4SetCidReporting(
            deviceIndex = deviceIndex,
            featureIndex = featureIndex,
            cid = cid,
            flags = flags,
            remapCid = 0,
            reportType = reportType,
            softwareId = softwareId
        )
    }

    fun parseReprogV4CidInfo(response: HidppPacket): ReprogControlInfo {
        val p = response.payload
        fun u8(idx: Int): Int = if (idx < p.size) p[idx].toInt() and 0xFF else 0
        val cid = (u8(0) shl 8) or u8(1)
        val taskId = (u8(2) shl 8) or u8(3)
        val flags = u8(4)
        val pos = u8(5)
        val group = u8(6)
        val groupMask = u8(7)
        val additionalFlags = u8(8)
        return ReprogControlInfo(
            cid = cid,
            taskId = taskId,
            flags = flags,
            pos = pos,
            group = group,
            groupMask = groupMask,
            additionalFlags = additionalFlags
        )
    }

    /**
     * Parses 0x1B04 Event 0 (divertedButtonsEvent): up to 4 uint16 big-endian CIDs currently held down.
     */
    fun parseDivertedButtonsEvent(packet: HidppPacket): List<Int> {
        val p = packet.payload
        val pressed = mutableListOf<Int>()
        for (i in 0 until 4) {
            val offset = i * 2
            if (offset + 1 >= p.size) break
            val cid = ((p[offset].toInt() and 0xFF) shl 8) or (p[offset + 1].toInt() and 0xFF)
            if (cid == 0) break
            pressed += cid
        }
        return pressed
    }
}

data class ReprogControlInfo(
    val cid: Int,
    val taskId: Int,
    val flags: Int,
    val pos: Int,
    val group: Int,
    val groupMask: Int,
    val additionalFlags: Int
) {
    val isMouse: Boolean get() = (flags and 0x01) != 0
    val isFKey: Boolean get() = (flags and 0x02) != 0
    val isHotKey: Boolean get() = (flags and 0x04) != 0
    val isFnToggle: Boolean get() = (flags and 0x08) != 0
    val isReprogrammable: Boolean get() = (flags and 0x10) != 0
    val isDivertable: Boolean get() = (flags and 0x20) != 0
    val isPersist: Boolean get() = (flags and 0x40) != 0
    val isVirtual: Boolean get() = (flags and 0x80) != 0
    val isRawXyCapable: Boolean get() = (additionalFlags and 0x01) != 0
    val isProtectedPrimaryClick: Boolean get() = isProtectedPrimaryClick(cid)

    val cidHex: String get() = "0x%04X".format(cid)

    companion object {
        const val CID_LEFT_CLICK = 0x0050
        const val CID_RIGHT_CLICK = 0x0051
        const val CID_MIDDLE_CLICK = 0x0052
        const val CID_BACK = 0x0053
        const val CID_FORWARD = 0x0056
        const val CID_GESTURE_BUTTON = 0x00C3
        const val CID_SMART_SHIFT = 0x00C4
        const val CID_THUMB_HAPTIC_PANEL = 0x01A0
        const val CID_AUX_SPECIAL = 0x00D7

        fun isProtectedPrimaryClick(cid: Int): Boolean =
            cid == CID_LEFT_CLICK || cid == CID_RIGHT_CLICK

        fun describeCidKo(cid: Int): String = when (cid) {
            CID_LEFT_CLICK -> "좌클릭"
            CID_RIGHT_CLICK -> "우클릭"
            CID_MIDDLE_CLICK -> "가운데 휠 클릭"
            CID_BACK -> "사이드 뒤 버튼"
            CID_FORWARD -> "사이드 앞 버튼"
            CID_GESTURE_BUTTON -> "제스처 버튼 (앞·뒤 키 위)"
            CID_SMART_SHIFT -> "휠 모드 전환 (SmartShift)"
            CID_THUMB_HAPTIC_PANEL -> "엄지 햅틱 패널 (Actions Ring)"
            CID_AUX_SPECIAL -> "보조 특수 버튼"
            else -> "HID++ 버튼"
        }
    }
}

data class FeatureResolution(
    val featureIndex: Int,
    val featureTypeFlags: Int,
    val featureVersion: Int
) {
    val isSupported: Boolean get() = featureIndex != 0
}

data class ProtocolVersionInfo(
    val major: Int,
    val minor: Int,
    val echoedPingData: Byte
)

data class ChangeHostInfo(
    val hostCount: Int,
    val currentHostIndex: Int,
    val enhancedHostSwitchSupported: Boolean
) {
    val currentHostDisplayNumber: Int get() = currentHostIndex + 1
}

data class HostsInfoSummary(
    val capabilityFlags: Int,
    val hostCount: Int,
    val currentHostIndex: Int
)

enum class LogiDeviceKind(val code: Int, val labelKo: String) {
    KEYBOARD(0, "키보드"),
    REMOTE_CONTROL(1, "리모컨"),
    NUMPAD(2, "넘패드"),
    MOUSE(3, "마우스"),
    TOUCHPAD(4, "터치패드"),
    TRACKBALL(5, "트랙볼"),
    PRESENTER(6, "프레젠터"),
    RECEIVER(7, "수신기"),
    HEADSET(8, "헤드셋"),
    UNKNOWN(-1, "알 수 없음");

    companion object {
        fun fromCode(code: Int): LogiDeviceKind = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}
