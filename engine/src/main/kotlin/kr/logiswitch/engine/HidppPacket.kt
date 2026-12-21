package kr.logiswitch.engine

/**
 * HID++ 2.0 Report types.
 * - SHORT: Report ID 0x10, total 7 bytes (4-byte header + 3-byte params)
 * - LONG:  Report ID 0x11, total 20 bytes (4-byte header + 16-byte params)
 */
enum class ReportType(val reportId: Byte, val totalLength: Int, val payloadLength: Int) {
    SHORT(0x10.toByte(), 7, 3),
    LONG(0x11.toByte(), 20, 16);

    companion object {
        fun fromReportId(id: Byte): ReportType? = when (id) {
            SHORT.reportId -> SHORT
            LONG.reportId -> LONG
            else -> null
        }
    }
}

/**
 * Standard HID++ 2.0 feature IDs.
 */
object HidppFeatureId {
    const val ROOT = 0x0000
    const val FEATURE_SET = 0x0001
    const val DEVICE_NAME = 0x0005
    const val CHANGE_HOST = 0x1814
    const val HOSTS_INFO = 0x1815
    const val REPROG_CONTROLS_V4 = 0x1B04
    const val WIRELESS_DEVICE_STATUS = 0x1D4B
}

/**
 * Wire framing modes for BLE HID++ transports.
 * - BLE_18B: Logitech Vendor BLE++ (00010001): omits ReportID (0x11) and DeviceIndex (0xFF) -> 18 bytes [featIdx, funcSw, 16B params]
 * - LONG_20B: Standard 20-byte Long HID++ report [0x11, devIdx, featIdx, funcSw, 16B params]
 * - BODY_19B: HOGP Report without ReportID -> 19 bytes [devIdx, featIdx, funcSw, 16B params]
 */
enum class BleWireFraming(val byteLength: Int, val label: String) {
    BLE_18B(18, "18B(BLE++ ReportID+DevIdx 제외)"),
    LONG_20B(20, "20B(ReportID+DevIdx 포함)"),
    BODY_19B(19, "19B(ReportID 제외)")
}

/**
 * HID++ 2.0 standard error codes returned when featureIndex == 0xFF.
 */
enum class HidppErrorCode(val code: Int, val description: String) {
    NO_ERROR(0x00, "No error"),
    UNKNOWN(0x01, "Unknown error"),
    INVALID_ARGUMENT(0x02, "Invalid argument"),
    OUT_OF_RANGE(0x03, "Out of range"),
    HW_ERROR(0x04, "Hardware error"),
    LOGITECH_INTERNAL(0x05, "Logitech internal error"),
    INVALID_FEATURE_INDEX(0x06, "Invalid feature index"),
    INVALID_FUNCTION_ID(0x07, "Invalid function ID"),
    BUSY(0x08, "Device busy"),
    UNSUPPORTED(0x09, "Unsupported"),
    INVALID_DEVICE_INDEX(0x0B, "Invalid device index");

    companion object {
        fun fromCode(code: Int): HidppErrorCode? = entries.firstOrNull { it.code == (code and 0xFF) }
    }
}

/**
 * HID++ 1.0 receiver error codes returned when featureIndex (subId) == 0x8F.
 */
enum class Hidpp10ErrorCode(val code: Int, val description: String) {
    SUCCESS(0x00, "Success"),
    INVALID_SUB_ID(0x01, "Invalid SubID / command"),
    INVALID_ADDRESS(0x02, "Invalid address"),
    INVALID_VALUE(0x03, "Invalid value"),
    CONNECT_FAIL(0x04, "Connection request failed"),
    TOO_MANY_DEVICES(0x05, "Too many devices"),
    ALREADY_EXISTS(0x06, "Already exists"),
    BUSY(0x07, "Busy"),
    UNKNOWN_DEVICE(0x08, "Unknown device"),
    RESOURCE_ERROR(0x09, "Resource error"),
    REQUEST_UNAVAILABLE(0x0A, "Request unavailable"),
    INVALID_PARAM_VALUE(0x0B, "Invalid parameter value"),
    WRONG_PIN_CODE(0x0C, "Wrong PIN code");

    companion object {
        fun fromCode(code: Int): Hidpp10ErrorCode? = entries.firstOrNull { it.code == (code and 0xFF) }
    }
}

/**
 * Immutable HID++ 2.0 packet representation.
 */
data class HidppPacket(
    val reportType: ReportType,
    val deviceIndex: Int,
    val featureIndex: Int,
    val functionId: Int,
    val softwareId: Int = DEFAULT_SOFTWARE_ID,
    val payload: ByteArray = ByteArray(0)
) {
    init {
        require(deviceIndex in 0..0xFF) { "deviceIndex out of range: $deviceIndex" }
        require(featureIndex in 0..0xFF) { "featureIndex out of range: $featureIndex" }
        require(functionId in 0..0x0F) { "functionId must be 0..15, got $functionId" }
        require(softwareId in 0..0x0F) { "softwareId must be 0..15, got $softwareId" }
        require(payload.size <= reportType.payloadLength) {
            "Payload size ${payload.size} exceeds ${reportType.name} max (${reportType.payloadLength})"
        }
    }

    /**
     * Encodes this packet into exact wire bytes (7 bytes for SHORT, 20 bytes for LONG).
     */
    fun toBytes(): ByteArray {
        val out = ByteArray(reportType.totalLength)
        out[0] = reportType.reportId
        out[1] = (deviceIndex and 0xFF).toByte()
        out[2] = (featureIndex and 0xFF).toByte()
        out[3] = (((functionId and 0x0F) shl 4) or (softwareId and 0x0F)).toByte()
        payload.copyInto(out, destinationOffset = 4)
        return out
    }

    /**
     * Returns raw byte array excluding report ID (useful when BLE HOGP characteristic
     * already implies the Report ID via its 0x2908 Report Reference descriptor).
     */
    fun toBytesWithoutReportId(): ByteArray {
        val full = toBytes()
        return full.copyOfRange(1, full.size)
    }

    /**
     * Returns 18-byte Logitech Vendor BLE++ frame excluding both Report ID (0x11) and Device Index (0xFF):
     * [featureIndex, (functionId << 4) | softwareId, payload[0..15]].
     */
    fun toBytesBle18(): ByteArray {
        val out = ByteArray(18)
        out[0] = (featureIndex and 0xFF).toByte()
        out[1] = (((functionId and 0x0F) shl 4) or (softwareId and 0x0F)).toByte()
        val copyLen = minOf(payload.size, 16)
        payload.copyInto(out, destinationOffset = 2, startIndex = 0, endIndex = copyLen)
        return out
    }

    fun toBytesForFraming(framing: BleWireFraming): ByteArray = when (framing) {
        BleWireFraming.BLE_18B -> toBytesBle18()
        BleWireFraming.LONG_20B -> toBytes()
        BleWireFraming.BODY_19B -> toBytesWithoutReportId()
    }

    fun isHidpp20Error(): Boolean = featureIndex == ERROR_FEATURE_INDEX_20

    fun isHidpp10Error(): Boolean = featureIndex == ERROR_SUB_ID_10

    fun parseHidpp20Error(): Hidpp20ErrorInfo? {
        if (!isHidpp20Error()) return null
        val full = toBytes()
        val origFeatureIndex = full[3].toInt() and 0xFF
        val origFuncSw = full[4].toInt() and 0xFF
        val errCodeInt = full[5].toInt() and 0xFF
        return Hidpp20ErrorInfo(
            originalFeatureIndex = origFeatureIndex,
            originalFunctionId = (origFuncSw ushr 4) and 0x0F,
            originalSoftwareId = origFuncSw and 0x0F,
            errorCodeRaw = errCodeInt,
            errorCode = HidppErrorCode.fromCode(errCodeInt)
        )
    }

    fun parseHidpp10Error(): Hidpp10ErrorInfo? {
        if (!isHidpp10Error()) return null
        val full = toBytes()
        val origSubId = full[3].toInt() and 0xFF
        val origAddr = full[4].toInt() and 0xFF
        val errCodeInt = full[5].toInt() and 0xFF
        return Hidpp10ErrorInfo(
            originalSubId = origSubId,
            originalAddress = origAddr,
            errorCodeRaw = errCodeInt,
            errorCode = Hidpp10ErrorCode.fromCode(errCodeInt)
        )
    }

    fun toHexString(): String = toBytes().joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HidppPacket) return false
        return reportType == other.reportType &&
            deviceIndex == other.deviceIndex &&
            featureIndex == other.featureIndex &&
            functionId == other.functionId &&
            softwareId == other.softwareId &&
            toBytes().contentEquals(other.toBytes())
    }

    override fun hashCode(): Int = toBytes().contentHashCode()

    companion object {
        const val DEFAULT_SOFTWARE_ID = 0x0A
        const val DIRECT_DEVICE_INDEX = 0xFF
        const val ERROR_FEATURE_INDEX_20 = 0xFF
        const val ERROR_SUB_ID_10 = 0x8F

        /**
         * Decodes raw wire bytes into a [HidppPacket].
         * Accepts exact 7-byte (0x10) or 20-byte (0x11) frames, or buffers with trailing bytes
         * as long as the buffer is at least the report's wire length.
         */
        fun decode(raw: ByteArray): Result<HidppPacket> {
            if (raw.isEmpty()) {
                return Result.failure(IllegalArgumentException("Empty HID++ packet"))
            }
            val type = ReportType.fromReportId(raw[0])
                ?: return Result.failure(
                    IllegalArgumentException("Unsupported report ID: 0x%02X".format(raw[0].toInt() and 0xFF))
                )
            if (raw.size < type.totalLength) {
                return Result.failure(
                    IllegalArgumentException(
                        "Packet too short for ${type.name}: expected >=${type.totalLength}, got ${raw.size}"
                    )
                )
            }
            val deviceIndex = raw[1].toInt() and 0xFF
            val featureIndex = raw[2].toInt() and 0xFF
            val funcSw = raw[3].toInt() and 0xFF
            val functionId = (funcSw ushr 4) and 0x0F
            val softwareId = funcSw and 0x0F
            val payload = raw.copyOfRange(4, type.totalLength)
            return Result.success(
                HidppPacket(
                    reportType = type,
                    deviceIndex = deviceIndex,
                    featureIndex = featureIndex,
                    functionId = functionId,
                    softwareId = softwareId,
                    payload = payload
                )
            )
        }

        /**
         * Decodes a payload that had its Report ID stripped (e.g., BLE HOGP Report Characteristic).
         */
        fun decodeWithoutReportId(reportType: ReportType, bodyWithoutReportId: ByteArray): Result<HidppPacket> {
            val expectedBody = reportType.totalLength - 1
            if (bodyWithoutReportId.size < expectedBody) {
                return Result.failure(
                    IllegalArgumentException(
                        "Body too short for ${reportType.name}: expected >=$expectedBody, got ${bodyWithoutReportId.size}"
                    )
                )
            }
            val full = ByteArray(reportType.totalLength)
            full[0] = reportType.reportId
            bodyWithoutReportId.copyInto(full, destinationOffset = 1, startIndex = 0, endIndex = expectedBody)
            return decode(full)
        }

        /**
         * Decodes an 18-byte Logitech Vendor BLE++ frame ([featureIdx, funcSw, 16B params])
         * by normalizing it into a standard LONG HidppPacket with [deviceIndex] (default 0xFF).
         */
        fun decodeBle18(raw18: ByteArray, deviceIndex: Int = DIRECT_DEVICE_INDEX): Result<HidppPacket> {
            if (raw18.size < 18) {
                return Result.failure(
                    IllegalArgumentException("BLE18 packet too short: expected >=18, got ${raw18.size}")
                )
            }
            val full = ByteArray(20)
            full[0] = ReportType.LONG.reportId
            full[1] = (deviceIndex and 0xFF).toByte()
            raw18.copyInto(full, destinationOffset = 2, startIndex = 0, endIndex = 18)
            return decode(full)
        }

        /**
         * Auto-decodes incoming BLE/USB HID++ frames across 18B (BLE++), 19B (HOGP Long),
         * 6B (HOGP Short), 20B (Long 0x11), and 7B (Short 0x10).
         */
        fun decodeAuto(raw: ByteArray, defaultDeviceIndex: Int = DIRECT_DEVICE_INDEX): Result<HidppPacket> {
            return when (raw.size) {
                18 -> decodeBle18(raw, defaultDeviceIndex)
                19 -> decodeWithoutReportId(ReportType.LONG, raw)
                6 -> decodeWithoutReportId(ReportType.SHORT, raw)
                else -> decode(raw).recoverCatching {
                    if (raw.size >= 18) {
                        decodeBle18(raw, defaultDeviceIndex).getOrThrow()
                    } else {
                        throw it
                    }
                }
            }
        }

        fun short(
            deviceIndex: Int,
            featureIndex: Int,
            functionId: Int,
            payload: ByteArray = ByteArray(0),
            softwareId: Int = DEFAULT_SOFTWARE_ID
        ): HidppPacket = HidppPacket(
            reportType = ReportType.SHORT,
            deviceIndex = deviceIndex,
            featureIndex = featureIndex,
            functionId = functionId,
            softwareId = softwareId,
            payload = payload
        )

        fun long(
            deviceIndex: Int,
            featureIndex: Int,
            functionId: Int,
            payload: ByteArray = ByteArray(0),
            softwareId: Int = DEFAULT_SOFTWARE_ID
        ): HidppPacket = HidppPacket(
            reportType = ReportType.LONG,
            deviceIndex = deviceIndex,
            featureIndex = featureIndex,
            functionId = functionId,
            softwareId = softwareId,
            payload = payload
        )
    }
}

data class Hidpp20ErrorInfo(
    val originalFeatureIndex: Int,
    val originalFunctionId: Int,
    val originalSoftwareId: Int,
    val errorCodeRaw: Int,
    val errorCode: HidppErrorCode?
) {
    override fun toString(): String {
        val desc = errorCode?.description ?: "Unknown(0x%02X)".format(errorCodeRaw)
        return "HID++ 2.0 Error(feat=0x%02X, func=0x%X, sw=0x%X, code=0x%02X: %s)".format(
            originalFeatureIndex, originalFunctionId, originalSoftwareId, errorCodeRaw, desc
        )
    }
}

data class Hidpp10ErrorInfo(
    val originalSubId: Int,
    val originalAddress: Int,
    val errorCodeRaw: Int,
    val errorCode: Hidpp10ErrorCode?
) {
    override fun toString(): String {
        val desc = errorCode?.description ?: "Unknown(0x%02X)".format(errorCodeRaw)
        return "HID++ 1.0 Error(subId=0x%02X, addr=0x%02X, code=0x%02X: %s)".format(
            originalSubId, originalAddress, errorCodeRaw, desc
        )
    }
}
