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
        val capabilityFlags = if (p.isNotEmpty()) p[0].toInt() and 0xFF else 0
        val numHosts = if (p.size > 1) p[1].toInt() and 0xFF else 0
        val currentHost = if (p.size > 2) p[2].toInt() and 0xFF else 0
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
