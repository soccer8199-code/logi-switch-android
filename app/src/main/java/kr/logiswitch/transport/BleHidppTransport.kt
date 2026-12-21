package kr.logiswitch.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.TransportKind
import kr.logiswitch.engine.BleWireFraming
import kr.logiswitch.engine.HidppFeatureId
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HidppTransport
import kr.logiswitch.engine.ReportType
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object BleUuidCatalog {
    val SERVICE_HID: UUID = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb")
    val SERVICE_BATTERY: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val SERVICE_DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    val SERVICE_GENERIC_ACCESS: UUID = UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
    val SERVICE_GENERIC_ATTR: UUID = UUID.fromString("00001801-0000-1000-8000-00805f9b34fb")
    val SERVICE_LOGI_VENDOR_HIDPP: UUID = UUID.fromString("00010000-0000-1000-8000-011f2000046d")

    val CHAR_HID_REPORT: UUID = UUID.fromString("00002a4d-0000-1000-8000-00805f9b34fb")
    val CHAR_HID_REPORT_MAP: UUID = UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb")
    val CHAR_LOGI_VENDOR_HIDPP: UUID = UUID.fromString("00010001-0000-1000-8000-011f2000046d")

    val DESC_CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val DESC_REPORT_REF: UUID = UUID.fromString("00002908-0000-1000-8000-00805f9b34fb")

    fun describeService(uuid: UUID): String = when (uuid) {
        SERVICE_HID -> "HID over GATT (HOGP 0x1812)"
        SERVICE_BATTERY -> "Battery Service (0x180F)"
        SERVICE_DEVICE_INFO -> "Device Information (0x180A)"
        SERVICE_GENERIC_ACCESS -> "Generic Access (0x1800)"
        SERVICE_GENERIC_ATTR -> "Generic Attribute (0x1801)"
        SERVICE_LOGI_VENDOR_HIDPP -> "Logitech Vendor HID++ (0x00010000)"
        else -> "Custom/Other"
    }

    fun describeGattStatus(status: Int): String = when (status) {
        BluetoothGatt.GATT_SUCCESS -> "GATT_SUCCESS(0)"
        BluetoothGatt.GATT_READ_NOT_PERMITTED -> "GATT_READ_NOT_PERMITTED(2) - OS/기기 읽기 차단"
        BluetoothGatt.GATT_WRITE_NOT_PERMITTED -> "GATT_WRITE_NOT_PERMITTED(3) - OS/기기 쓰기 차단"
        BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION -> "GATT_INSUFFICIENT_AUTHENTICATION(5) - 페어링/인증 부족"
        BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED -> "GATT_REQUEST_NOT_SUPPORTED(6)"
        BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH -> "GATT_INVALID_ATTRIBUTE_LENGTH(13) - 특성 쓰기 길이 불일치"
        BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION -> "GATT_INSUFFICIENT_ENCRYPTION(15) - 암호화 필요"
        8 -> "GATT_CONN_TIMEOUT(8) - 연결 시간 초과"
        19 -> "GATT_CONN_TERMINATE_PEER_USER(19) - 기기가 연결 종료 (호스트 전환 또는 슬립)"
        22 -> "GATT_CONN_TERMINATE_LOCAL_HOST(22) - 로컬 호스트 연결 종료"
        133 -> "GATT_ERROR(133) - 안드로이드 BLE 스택 일반 오류 (재시도 또는 재연결 필요)"
        BluetoothGatt.GATT_FAILURE -> "GATT_FAILURE(257)"
        else -> "GATT_STATUS($status)"
    }

    fun describeBluetoothStatusCode(code: Int): String = when (code) {
        0 -> "SUCCESS(0)"
        1 -> "ERROR_UNKNOWN(1)"
        2 -> "ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION(2)"
        6 -> "ERROR_PROFILE_SERVICE_NOT_BOUND(6)"
        200 -> "ERROR_GATT_WRITE_NOT_ALLOWED(200)"
        201 -> "ERROR_GATT_WRITE_REQUEST_BUSY(201)"
        else -> "BT_STATUS($code)"
    }

    fun describeWriteType(writeType: Int): String = when (writeType) {
        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT -> "WRITE_DEFAULT"
        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE -> "WRITE_NO_RESPONSE"
        BluetoothGattCharacteristic.WRITE_TYPE_SIGNED -> "WRITE_SIGNED"
        else -> "WRITE_TYPE($writeType)"
    }

    fun describeProperties(props: Int): String {
        val list = mutableListOf<String>()
        if ((props and BluetoothGattCharacteristic.PROPERTY_READ) != 0) list += "READ"
        if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) list += "WRITE"
        if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) list += "WRITE_NR"
        if ((props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) list += "NOTIFY"
        if ((props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) list += "INDICATE"
        return if (list.isEmpty()) "NONE(0x%X)".format(props) else list.joinToString("|")
    }
}

/**
 * Direct BLE GATT HID++ 2.0 Transport & Diagnostic Manager.
 */
class BleHidppTransport private constructor(
    private val gatt: BluetoothGatt,
    private val txChar: BluetoothGattCharacteristic,
    @Volatile var wireFraming: BleWireFraming,
    val isVendorService: Boolean,
    val exposedServiceUuids: List<String>,
    private val callback: InternalGattCallback,
    override val transportName: String
) : HidppTransport, Closeable {

    override val preferredReportType: ReportType = ReportType.LONG

    @Volatile
    var onUnsolicitedPacket: ((HidppPacket) -> Unit)? = null
        set(value) {
            field = value
            callback.onIncomingPacket = value
        }

    @Volatile
    var onDisconnected: ((status: Int) -> Unit)? = null
        set(value) {
            field = value
            callback.onDisconnectedCallback = value
        }

    /**
     * Probes HID++ Root Ping across wire framing lengths:
     * - Vendor HID++ (00010001): 18B -> 20B -> 19B
     * - HOGP (0x1812): 19B -> 18B -> 20B
     *
     * Advances to the next framing ONLY on:
     * 1) GATT_INVALID_ATTRIBUTE_LENGTH (status 13), OR
     * 2) HidppTimeoutException (write succeeded, no reply in that framing).
     * Immediately stops on permission/auth/encryption errors (3, 5, 15) or API 33+ immediate rejections.
     */
    fun probeHidppFraming(session: HidppSession): Result<kr.logiswitch.engine.ProtocolVersionInfo> {
        val candidates = if (isVendorService) {
            listOf(BleWireFraming.BLE_18B, BleWireFraming.LONG_20B, BleWireFraming.BODY_19B)
        } else {
            listOf(BleWireFraming.BODY_19B, BleWireFraming.BLE_18B, BleWireFraming.LONG_20B)
        }

        var lastResult: Result<kr.logiswitch.engine.ProtocolVersionInfo> =
            Result.failure(IllegalStateException("프레이밍 후보가 비어 있습니다."))

        for ((idx, framing) in candidates.withIndex()) {
            wireFraming = framing
            DiagnosticLogBus.log("BLE-HID++", "$transportName Ping 시도 #${idx + 1} [${framing.label}]")
            val res = session.ping(timeoutMs = 1200L)
            if (res.isSuccess) {
                val v = res.getOrThrow()
                DiagnosticLogBus.log("BLE-HID++", "$transportName Ping 성공 [${framing.label}]: HID++ v${v.major}.${v.minor}")
                return res
            }
            lastResult = res
            val err = res.exceptionOrNull()
            if (!shouldRetryAlternateFraming(err)) {
                DiagnosticLogBus.log(
                    "BLE-HID++",
                    "$transportName Ping #${idx + 1} 비길이 쓰기/권한 오류로 즉시 중단: ${err?.message}"
                )
                return res
            }
            if (idx + 1 < candidates.size) {
                DiagnosticLogBus.log(
                    "BLE-HID++",
                    "$transportName Ping #${idx + 1} [${framing.label}] 실패(${err?.message}) → 다음 길이(${candidates[idx + 1].label}) 폴백"
                )
            }
        }
        return lastResult
    }

    override fun send(packet: HidppPacket): Result<Unit> {
        val bytes = packet.toBytesForFraming(wireFraming)
        return callback.writeCharacteristicBlocking(gatt, txChar, bytes, 1500L)
    }

    override fun receive(timeoutMs: Long): Result<HidppPacket?> {
        val raw = callback.incomingQueue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: return Result.success(null)
        return HidppPacket.decodeAuto(raw, HidppPacket.DIRECT_DEVICE_INDEX)
    }

    override fun close() {
        try {
            @SuppressLint("MissingPermission")
            gatt.disconnect()
            @SuppressLint("MissingPermission")
            gatt.close()
        } catch (_: Throwable) {
        }
    }

    private class InternalGattCallback(private val deviceLabel: String) : BluetoothGattCallback() {
        val connectedLatch = CountDownLatch(1)
        val servicesLatch = CountDownLatch(1)
        val lastConnectStatus = AtomicInteger(-1)
        val lastServicesStatus = AtomicInteger(-1)

        @Volatile
        private var writeLatch: CountDownLatch? = null
        private val lastWriteStatus = AtomicInteger(-1)

        @Volatile
        private var descReadLatch: CountDownLatch? = null
        @Volatile
        private var lastDescReadValue: ByteArray? = null

        @Volatile
        private var descWriteLatch: CountDownLatch? = null
        private val lastDescWriteStatus = AtomicInteger(-1)

        val incomingQueue = LinkedBlockingQueue<ByteArray>()

        @Volatile
        var onIncomingPacket: ((HidppPacket) -> Unit)? = null

        @Volatile
        var onDisconnectedCallback: ((status: Int) -> Unit)? = null

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            try {
                lastConnectStatus.set(status)
                val stateName = when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
                    BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
                    else -> "STATE($newState)"
                }
                DiagnosticLogBus.log(
                    "BLE",
                    "$deviceLabel 연결 상태 변경: $stateName, ${BleUuidCatalog.describeGattStatus(status)}"
                )
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    connectedLatch.countDown()
                    val started = gatt.discoverServices()
                    if (!started) {
                        DiagnosticLogBus.log("BLE", "$deviceLabel discoverServices()가 false를 반환했습니다.")
                        lastServicesStatus.set(BluetoothGatt.GATT_FAILURE)
                        servicesLatch.countDown()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connectedLatch.countDown()
                    servicesLatch.countDown()
                    writeLatch?.countDown()
                    runCatching { onDisconnectedCallback?.invoke(status) }
                }
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE", "$deviceLabel onConnectionStateChange 예외(${t.javaClass.simpleName}): ${t.message}")
                lastConnectStatus.set(BluetoothGatt.GATT_FAILURE)
                lastServicesStatus.set(BluetoothGatt.GATT_FAILURE)
                connectedLatch.countDown()
                servicesLatch.countDown()
                writeLatch?.countDown()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            lastServicesStatus.set(status)
            DiagnosticLogBus.log(
                "BLE",
                "$deviceLabel 서비스 탐색 완료: ${BleUuidCatalog.describeGattStatus(status)}, 총 ${gatt.services.size}개 서비스"
            )
            servicesLatch.countDown()
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            lastWriteStatus.set(status)
            if (status != BluetoothGatt.GATT_SUCCESS) {
                DiagnosticLogBus.log(
                    "BLE",
                    "$deviceLabel Write 실패 (${characteristic.uuid}): ${BleUuidCatalog.describeGattStatus(status)}"
                )
            }
            writeLatch?.countDown()
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            val value = characteristic.value ?: return
            handleNotify(characteristic.uuid, value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotify(characteristic.uuid, value)
        }

        private fun handleNotify(uuid: UUID, value: ByteArray) {
            val hex = value.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
            DiagnosticLogBus.log("BLE-RX", "$deviceLabel [$uuid] (${value.size}B): $hex")
            val copy = value.copyOf()
            incomingQueue.offer(copy)
            val listener = onIncomingPacket
            if (listener != null) {
                HidppPacket.decodeAuto(copy, HidppPacket.DIRECT_DEVICE_INDEX).onSuccess { pkt ->
                    runCatching { listener(pkt) }
                }
            }
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onDescriptorRead(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            lastDescReadValue = if (status == BluetoothGatt.GATT_SUCCESS) descriptor.value?.copyOf() else null
            descReadLatch?.countDown()
        }

        override fun onDescriptorRead(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
            value: ByteArray
        ) {
            lastDescReadValue = if (status == BluetoothGatt.GATT_SUCCESS) value.copyOf() else null
            descReadLatch?.countDown()
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            lastDescWriteStatus.set(status)
            DiagnosticLogBus.log(
                "BLE",
                "$deviceLabel onDescriptorWrite(${descriptor.uuid}): ${BleUuidCatalog.describeGattStatus(status)}"
            )
            descWriteLatch?.countDown()
        }

        @SuppressLint("MissingPermission")
        fun readDescriptorBlocking(gatt: BluetoothGatt, desc: BluetoothGattDescriptor, timeoutMs: Long): Result<ByteArray?> {
            return try {
                lastDescReadValue = null
                descReadLatch = CountDownLatch(1)
                val ok = gatt.readDescriptor(desc)
                if (!ok) return Result.success(null)
                descReadLatch?.await(timeoutMs, TimeUnit.MILLISECONDS)
                Result.success(lastDescReadValue)
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE", "$deviceLabel readDescriptor 예외(${t.javaClass.simpleName}): ${t.message}")
                Result.failure(t)
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        fun enableNotificationsBlocking(
            gatt: BluetoothGatt,
            char: BluetoothGattCharacteristic,
            timeoutMs: Long
        ): Result<String> {
            return try {
                val props = char.properties
                val propsStr = BleUuidCatalog.describeProperties(props)
                val hasNotify = (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                val hasIndicate = (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                if (!hasNotify && !hasIndicate) {
                    return Result.failure(
                        BleOpenException(
                            BleFailureStage.CCCD_SUBSCRIPTION_FAILED,
                            "선택된 특성에 NOTIFY/INDICATE 속성이 없습니다 (props=$propsStr)."
                        )
                    )
                }

                val localSetOk = gatt.setCharacteristicNotification(char, true)
                val cccd = char.getDescriptor(BleUuidCatalog.DESC_CCCD)
                if (cccd == null) {
                    DiagnosticLogBus.log("BLE-DIAG", "CCCD(0x2902) 디스크립터 없음 (localNotify=$localSetOk, props=$propsStr)")
                    return Result.success("localOnly=$localSetOk")
                }

                val enableValue = if (hasNotify) {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                } else {
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                }
                val modeLabel = if (hasNotify) "NOTIFY" else "INDICATE"

                descWriteLatch = CountDownLatch(1)
                lastDescWriteStatus.set(-1)

                val initiatedCode: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, enableValue)
                } else {
                    cccd.value = enableValue
                    if (gatt.writeDescriptor(cccd)) 0 else 1
                }

                if (initiatedCode != 0) {
                    val codeDesc = BleUuidCatalog.describeBluetoothStatusCode(initiatedCode)
                    return Result.failure(
                        BleOpenException(
                            BleFailureStage.CCCD_SUBSCRIPTION_FAILED,
                            "CCCD($modeLabel) writeDescriptor 즉시 거부: return=$codeDesc (props=$propsStr, localNotify=$localSetOk)"
                        )
                    )
                }

                val completed = descWriteLatch?.await(timeoutMs, TimeUnit.MILLISECONDS) ?: false
                val cbStatus = lastDescWriteStatus.get()
                if (!completed) {
                    return Result.failure(
                        BleOpenException(
                            BleFailureStage.CCCD_SUBSCRIPTION_FAILED,
                            "CCCD($modeLabel) onDescriptorWrite 콜백 타임아웃 (${timeoutMs}ms, return=SUCCESS(0))"
                        )
                    )
                }
                if (cbStatus != BluetoothGatt.GATT_SUCCESS) {
                    return Result.failure(
                        BleOpenException(
                            BleFailureStage.CCCD_SUBSCRIPTION_FAILED,
                            "CCCD($modeLabel) 콜백 실패: return=SUCCESS(0), callback=${BleUuidCatalog.describeGattStatus(cbStatus)}"
                        )
                    )
                }

                Result.success("$modeLabel return=SUCCESS(0), callback=GATT_SUCCESS(0)")
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE", "$deviceLabel enableNotifications 예외(${t.javaClass.simpleName}): ${t.message}")
                Result.failure(
                    BleOpenException(
                        BleFailureStage.CCCD_SUBSCRIPTION_FAILED,
                        "CCCD 구독 예외(${t.javaClass.simpleName}): ${t.message}"
                    )
                )
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        fun writeCharacteristicBlocking(
            gatt: BluetoothGatt,
            char: BluetoothGattCharacteristic,
            bytes: ByteArray,
            timeoutMs: Long
        ): Result<Unit> {
            return try {
                val props = char.properties
                val propsStr = BleUuidCatalog.describeProperties(props)
                val supportsDefault = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                val supportsNoResp = (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                if (!supportsDefault && !supportsNoResp) {
                    return Result.failure(
                        BleWriteRejectedException(
                            initiatedCode = -1,
                            callbackStatus = null,
                            writeType = -1,
                            reason = "특성에 쓰기 속성이 없습니다 (props=$propsStr)"
                        )
                    )
                }

                val candidateTypes = buildList {
                    if (supportsDefault) add(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                    if (supportsNoResp) add(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                }

                val hex = bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                var lastRejected: BleWriteRejectedException? = null

                for ((attemptIdx, writeType) in candidateTypes.withIndex()) {
                    val wtLabel = BleUuidCatalog.describeWriteType(writeType)
                    DiagnosticLogBus.log("BLE-TX", "$deviceLabel [${char.uuid}] ($wtLabel, props=$propsStr, ${bytes.size}B): $hex")

                    writeLatch = CountDownLatch(1)
                    lastWriteStatus.set(-1)

                    val initiatedCode: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(char, bytes, writeType)
                    } else {
                        char.writeType = writeType
                        char.value = bytes
                        if (gatt.writeCharacteristic(char)) 0 else 1
                    }

                    if (initiatedCode != 0) {
                        val codeDesc = BleUuidCatalog.describeBluetoothStatusCode(initiatedCode)
                        val err = BleWriteRejectedException(
                            initiatedCode = initiatedCode,
                            callbackStatus = null,
                            writeType = writeType,
                            reason = "writeCharacteristic 즉시 거부: return=$codeDesc, writeType=$wtLabel, props=$propsStr"
                        )
                        DiagnosticLogBus.log("BLE-TX", "$deviceLabel ${err.message}")
                        lastRejected = err
                        // Only try alternate writeType if both flags are advertised AND error is WRITE_NOT_ALLOWED(200)
                        if (initiatedCode == 200 && attemptIdx + 1 < candidateTypes.size) {
                            continue
                        }
                        return Result.failure(err)
                    }

                    val completed = writeLatch?.await(timeoutMs, TimeUnit.MILLISECONDS) ?: false
                    val cbStatus = lastWriteStatus.get()
                    if (!completed) {
                        return Result.failure(
                            BleWriteRejectedException(
                                initiatedCode = 0,
                                callbackStatus = null,
                                writeType = writeType,
                                reason = "onCharacteristicWrite 콜백 타임아웃 (${timeoutMs}ms, return=SUCCESS(0), writeType=$wtLabel)"
                            )
                        )
                    }
                    if (cbStatus == BluetoothGatt.GATT_SUCCESS) {
                        return Result.success(Unit)
                    }
                    return Result.failure(
                        BleWriteRejectedException(
                            initiatedCode = 0,
                            callbackStatus = cbStatus,
                            writeType = writeType,
                            reason = "onCharacteristicWrite 콜백 실패: return=SUCCESS(0), callback=${BleUuidCatalog.describeGattStatus(cbStatus)}, writeType=$wtLabel"
                        )
                    )
                }

                Result.failure(
                    lastRejected ?: BleWriteRejectedException(-1, null, -1, "writeCharacteristic 시도 실패")
                )
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE-TX", "$deviceLabel writeCharacteristic 예외(${t.javaClass.simpleName}): ${t.message}")
                Result.failure(
                    BleWriteRejectedException(
                        initiatedCode = -1,
                        callbackStatus = null,
                        writeType = -1,
                        reason = "writeCharacteristic 예외(${t.javaClass.simpleName}): ${t.message}"
                    )
                )
            }
        }
    }

    companion object {
        private val LOGI_KEYWORDS = listOf("MX", "LOGI", "ERGO", "LIFT", "PEBBLE", "K380", "K780", "M720", "MASTER", "KEYS", "ANYWHERE")

        /**
         * Pure testable helper verifying whether restricted HOGP(0x1812) descriptor reads must be skipped
         * because Logitech Vendor HID++ (00010000) is already present.
         */
        internal fun shouldSkipHogpDescriptorRead(exposedServiceUuids: List<UUID>): Boolean {
            return exposedServiceUuids.any { it == BleUuidCatalog.SERVICE_LOGI_VENDOR_HIDPP }
        }

        /**
         * Pure testable framing probe policy:
         * - Retries alternate framing length ONLY on:
         *   1) GATT_INVALID_ATTRIBUTE_LENGTH (callbackStatus == 13)
         *   2) HidppTimeoutException (write succeeded, no reply in that length)
         * - Immediately stops on permission/auth/encryption errors (3, 5, 15) or API 33+ immediate rejections.
         */
        internal fun shouldRetryAlternateFraming(error: Throwable?): Boolean {
            if (error is kr.logiswitch.engine.HidppTimeoutException) return true
            if (error is BleWriteRejectedException) {
                return error.initiatedCode == 0 &&
                    error.callbackStatus == BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
            }
            return false
        }

        @SuppressLint("MissingPermission")
        fun listPairedDevices(context: Context, onlyLogitech: Boolean = false): List<LogiDeviceEntry> {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return emptyList()
            val adapter: BluetoothAdapter = manager.adapter ?: return emptyList()
            val connectedAddrs = try {
                manager.getConnectedDevices(BluetoothProfile.GATT).map { it.address }.toSet()
            } catch (_: Throwable) {
                emptySet()
            }

            val bonded = try {
                adapter.bondedDevices?.toList().orEmpty()
            } catch (e: SecurityException) {
                DiagnosticLogBus.log("BLE", "블루투스 권한 부족으로 페어링 목록 조회 실패: ${e.message}")
                return emptyList()
            }

            return bonded
                .filter { dev ->
                    val name = dev.name.orEmpty().uppercase()
                    !onlyLogitech || LOGI_KEYWORDS.any { name.contains(it) }
                }
                .sortedWith(
                    compareByDescending<BluetoothDevice> { dev ->
                        val name = dev.name.orEmpty().uppercase()
                        LOGI_KEYWORDS.any { name.contains(it) }
                    }.thenBy { it.name.orEmpty() }
                )
                .map { dev ->
                    val name = dev.name ?: "이름 없는 BT 기기"
                    val isLogi = LOGI_KEYWORDS.any { name.uppercase().contains(it) }
                    val isConn = connectedAddrs.contains(dev.address)
                    val tag = if (isLogi) "Logitech BLE" else "BT 기기"
                    LogiDeviceEntry(
                        id = "ble:${dev.address}",
                        displayName = name,
                        subtitle = "$tag · ${dev.address}" + if (isConn) " · GATT 연결됨" else "",
                        transportKind = TransportKind.BLE,
                        bleAddress = dev.address,
                        connected = isConn
                    )
                }
        }

        @SuppressLint("MissingPermission")
        private fun safeCloseGatt(gatt: BluetoothGatt?) {
            if (gatt == null) return
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }

        /**
         * Connects to [address], dumps all GATT Services/Characteristics/Descriptors to [DiagnosticLogBus],
         * and returns an open [BleHidppTransport] if a usable HID++ characteristic is found.
         * Never throws uncaught exceptions; all failures are returned as Result.failure(BleOpenException).
         */
        @SuppressLint("MissingPermission")
        fun connectAndOpen(
            context: Context,
            address: String,
            dumpAllServices: Boolean = true,
            timeoutMs: Long = 7000L
        ): Result<BleHidppTransport> {
            var gatt: BluetoothGatt? = null
            return try {
                val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    ?: return Result.failure(BleOpenException(BleFailureStage.BLUETOOTH_OFF, "BluetoothManager를 사용할 수 없습니다."))
                val adapter = manager.adapter
                    ?: return Result.failure(BleOpenException(BleFailureStage.BLUETOOTH_OFF, "BluetoothAdapter가 없습니다."))
                if (!adapter.isEnabled) {
                    return Result.failure(BleOpenException(BleFailureStage.BLUETOOTH_OFF, "블루투스가 꺼져 있습니다."))
                }

                val device = try {
                    adapter.getRemoteDevice(address)
                } catch (e: IllegalArgumentException) {
                    return Result.failure(BleOpenException(BleFailureStage.GATT_CONNECT_FAILED, "잘못된 블루투스 기기 주소입니다."))
                }

                val label = try {
                    device.name?.trim()?.takeIf { it.isNotEmpty() } ?: "BLE 기기"
                } catch (_: SecurityException) {
                    "BLE 기기"
                }
                val cb = InternalGattCallback(label)
                DiagnosticLogBus.log("BLE", "=== $label GATT 연결 시작 ===")

                gatt = try {
                    device.connectGatt(context.applicationContext, false, cb, BluetoothDevice.TRANSPORT_LE)
                } catch (e: SecurityException) {
                    return Result.failure(
                        BleOpenException(BleFailureStage.PERMISSION_DENIED, "BLUETOOTH_CONNECT 권한이 필요합니다.")
                    )
                } catch (t: Throwable) {
                    return Result.failure(
                        BleOpenException(BleFailureStage.GATT_CONNECT_FAILED, "connectGatt 예외(${t.javaClass.simpleName}): ${t.message}")
                    )
                } ?: return Result.failure(
                    BleOpenException(BleFailureStage.GATT_CONNECT_FAILED, "connectGatt()가 null을 반환했습니다.")
                )

                if (!cb.connectedLatch.await(timeoutMs, TimeUnit.MILLISECONDS) ||
                    cb.lastConnectStatus.get() != BluetoothGatt.GATT_SUCCESS
                ) {
                    val st = cb.lastConnectStatus.get()
                    val detail = if (st == -1) "연결 타임아웃 (${timeoutMs}ms)" else BleUuidCatalog.describeGattStatus(st)
                    safeCloseGatt(gatt)
                    return Result.failure(
                        BleOpenException(BleFailureStage.GATT_CONNECT_FAILED, "BLE GATT 연결 실패: $detail")
                    )
                }

                if (!cb.servicesLatch.await(timeoutMs, TimeUnit.MILLISECONDS) ||
                    cb.lastServicesStatus.get() != BluetoothGatt.GATT_SUCCESS
                ) {
                    val st = cb.lastServicesStatus.get()
                    val detail = if (st == -1) "서비스 탐색 타임아웃 (${timeoutMs}ms)" else BleUuidCatalog.describeGattStatus(st)
                    safeCloseGatt(gatt)
                    return Result.failure(
                        BleOpenException(BleFailureStage.GATT_SERVICES_FAILED, "GATT 서비스 탐색 실패: $detail")
                    )
                }

                val servicesSnapshot = runCatching { gatt.services?.toList().orEmpty() }.getOrDefault(emptyList())
                val exposedShortUuids = servicesSnapshot.map { svc ->
                    val raw = svc.uuid.toString()
                    if (raw.endsWith("-0000-1000-8000-00805f9b34fb", ignoreCase = true)) {
                        "0x${raw.substring(4, 8).uppercase()}"
                    } else {
                        raw.substring(0, 8).uppercase()
                    }
                }
                DiagnosticLogBus.log(
                    "BLE",
                    "$label 노출 GATT 서비스(${exposedShortUuids.size}개): ${exposedShortUuids.joinToString(", ").ifEmpty { "없음" }}"
                )

                // PASS 1: Check Logitech Vendor HID++ service (00010000) FIRST without touching restricted HOGP (0x1812)!
                val vendorService = servicesSnapshot.firstOrNull { it.uuid == BleUuidCatalog.SERVICE_LOGI_VENDOR_HIDPP }
                val vendorHidppChar = vendorService?.let { svc ->
                    runCatching { svc.characteristics?.toList().orEmpty() }.getOrDefault(emptyList())
                        .firstOrNull { it.uuid == BleUuidCatalog.CHAR_LOGI_VENDOR_HIDPP }
                }

                val hasHogpService = servicesSnapshot.any { it.uuid == BleUuidCatalog.SERVICE_HID }
                var hogpHidppTxChar: BluetoothGattCharacteristic? = null
                var hogpHidppRxChar: BluetoothGattCharacteristic? = null

                if (vendorHidppChar != null) {
                    val vProps = BleUuidCatalog.describeProperties(vendorHidppChar.properties)
                    DiagnosticLogBus.log(
                        "BLE-DIAG",
                        "Logitech Vendor HID++ 우선 선택됨 (props=$vProps) — 제한된 HOGP(0x1812) 디스크립터 읽기 생략"
                    )
                    if (dumpAllServices) {
                        for (svc in servicesSnapshot) {
                            DiagnosticLogBus.log(
                                "GATT",
                                "Service: ${svc.uuid} [${BleUuidCatalog.describeService(svc.uuid)}]"
                            )
                            val charsSnapshot = runCatching { svc.characteristics?.toList().orEmpty() }.getOrDefault(emptyList())
                            for (ch in charsSnapshot) {
                                val propsStr = BleUuidCatalog.describeProperties(ch.properties)
                                val descList = runCatching {
                                    ch.descriptors?.joinToString(",") { it.uuid.toString().substring(4, 8) }.orEmpty()
                                }.getOrDefault("")
                                DiagnosticLogBus.log("GATT", "  └ Char: ${ch.uuid} ($propsStr) desc=[$descList]")
                            }
                        }
                    }
                } else {
                    // PASS 2: Vendor HID++ not found — inspect HOGP(0x1812) cautiously; abort & close on SecurityException
                    for (svc in servicesSnapshot) {
                        if (dumpAllServices) {
                            DiagnosticLogBus.log(
                                "GATT",
                                "Service: ${svc.uuid} [${BleUuidCatalog.describeService(svc.uuid)}]"
                            )
                        }
                        val charsSnapshot = runCatching { svc.characteristics?.toList().orEmpty() }.getOrDefault(emptyList())
                        for (ch in charsSnapshot) {
                            val propsStr = BleUuidCatalog.describeProperties(ch.properties)
                            var refSummary = ""
                            val refDesc = runCatching { ch.getDescriptor(BleUuidCatalog.DESC_REPORT_REF) }.getOrNull()
                            if (refDesc != null && svc.uuid == BleUuidCatalog.SERVICE_HID && ch.uuid == BleUuidCatalog.CHAR_HID_REPORT) {
                                val readRes = cb.readDescriptorBlocking(gatt, refDesc, 600L)
                                if (readRes.isFailure) {
                                    // Do NOT reuse a GATT session after a SecurityException / privileged denial
                                    val err = readRes.exceptionOrNull()
                                    val msg = "HOGP(0x1812) ReportRef 읽기 권한 거부(${err?.javaClass?.simpleName}): ${err?.message}. 실패 세션을 즉시 종료합니다."
                                    DiagnosticLogBus.log("BLE-DIAG", msg)
                                    safeCloseGatt(gatt)
                                    return Result.failure(
                                        BleOpenException(BleFailureStage.NO_HIDPP_CHARACTERISTIC, msg, exposedShortUuids)
                                    )
                                }
                                val refVal = readRes.getOrNull()
                                if (refVal != null && refVal.size >= 2) {
                                    val reportId = refVal[0].toInt() and 0xFF
                                    val reportType = refVal[1].toInt() and 0xFF
                                    refSummary = " [ReportRef id=0x%02X, type=%d]".format(reportId, reportType)
                                    if (reportId == 0x11 || reportId == 0x10) {
                                        val writable = (ch.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0
                                        val notifiable = (ch.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0
                                        if (writable && (reportType == 2 || hogpHidppTxChar == null)) {
                                            hogpHidppTxChar = ch
                                        }
                                        if (notifiable && (reportType == 1 || hogpHidppRxChar == null)) {
                                            hogpHidppRxChar = ch
                                        }
                                    }
                                }
                            }

                            if (dumpAllServices) {
                                val descList = runCatching {
                                    ch.descriptors?.joinToString(",") { it.uuid.toString().substring(4, 8) }.orEmpty()
                                }.getOrDefault("")
                                DiagnosticLogBus.log(
                                    "GATT",
                                    "  └ Char: ${ch.uuid} ($propsStr) desc=[$descList]$refSummary"
                                )
                            }

                            if (svc.uuid == BleUuidCatalog.SERVICE_HID &&
                                ch.uuid == BleUuidCatalog.CHAR_HID_REPORT &&
                                hogpHidppTxChar == null &&
                                ((ch.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0)
                            ) {
                                hogpHidppTxChar = ch
                            }
                        }
                    }
                }

                val chosen = vendorHidppChar ?: hogpHidppTxChar
                if (chosen == null) {
                    val svcListStr = exposedShortUuids.joinToString(", ").ifEmpty { "없음" }
                    val diagnosis = if (!hasHogpService) {
                        "BLE GATT 연결 및 서비스 탐색은 완료되었으나(노출 서비스: $svcListStr), " +
                            "HID over GATT(0x1812) 및 Logitech Vendor HID++(00010000) 특성이 앱에 노출되지 않았습니다."
                    } else {
                        "HOGP(0x1812) 서비스는 탐색되었으나 쓰기 가능한 HID++ Report(0x2A4D) 특성을 찾지 못했습니다(노출 서비스: $svcListStr)."
                    }
                    DiagnosticLogBus.log("BLE-DIAG", diagnosis)
                    safeCloseGatt(gatt)
                    return Result.failure(
                        BleOpenException(
                            stage = BleFailureStage.NO_HIDPP_CHARACTERISTIC,
                            reason = diagnosis,
                            exposedServices = exposedShortUuids
                        )
                    )
                }

                val isVendor = (chosen == vendorHidppChar)
                val notifyChar = if (isVendor) chosen else (hogpHidppRxChar ?: chosen)
                val txProps = BleUuidCatalog.describeProperties(chosen.properties)
                val rxProps = BleUuidCatalog.describeProperties(notifyChar.properties)
                DiagnosticLogBus.log(
                    "BLE-DIAG",
                    "선택된 HID++ 특성: tx=${chosen.uuid}($txProps), rx=${notifyChar.uuid}($rxProps) (${if (isVendor) "Logitech Vendor HID++" else "HOGP Report 0x2A4D"})"
                )

                val cccdRes = cb.enableNotificationsBlocking(gatt, notifyChar, 1500L)
                if (cccdRes.isFailure) {
                    val cccdErr = cccdRes.exceptionOrNull()
                    DiagnosticLogBus.log("BLE-DIAG", "알림(CCCD) 구독 실패 → 세션 종료: ${cccdErr?.message}")
                    safeCloseGatt(gatt)
                    return Result.failure(
                        cccdErr ?: BleOpenException(BleFailureStage.CCCD_SUBSCRIPTION_FAILED, "CCCD 구독 실패")
                    )
                }
                DiagnosticLogBus.log("BLE-DIAG", "알림(CCCD) 구독 완료: ${cccdRes.getOrNull()}")
                if (notifyChar != chosen) {
                    cb.enableNotificationsBlocking(gatt, chosen, 800L)
                }

                Result.success(
                    BleHidppTransport(
                        gatt = gatt,
                        txChar = chosen,
                        wireFraming = if (isVendor) BleWireFraming.BLE_18B else BleWireFraming.BODY_19B,
                        isVendorService = isVendor,
                        exposedServiceUuids = exposedShortUuids,
                        callback = cb,
                        transportName = "BLE($label)"
                    )
                )
            } catch (t: Throwable) {
                safeCloseGatt(gatt)
                val msg = "BLE 처리 중 예기치 않은 오류(${t.javaClass.simpleName}): ${t.message}"
                DiagnosticLogBus.log("BLE-ERR", msg)
                Result.failure(BleOpenException(BleFailureStage.GATT_CONNECT_FAILED, msg))
            }
        }

        /**
         * Runs full BLE diagnostic: GATT dump + HID++ Root ping + CHANGE_HOST (0x1814) query.
         * Never throws uncaught exceptions.
         */
        fun runFullDiagnostic(context: Context, address: String): String {
            DiagnosticLogBus.log("BLE-DIAG", "=== BLE GATT 진단 시작 ===")
            return try {
                val openRes = connectAndOpen(context, address, dumpAllServices = true)
                if (openRes.isFailure) {
                    val msg = "BLE 진단 종료(연결/특성 탐색 실패): ${openRes.exceptionOrNull()?.message}"
                    DiagnosticLogBus.log("BLE-DIAG", msg)
                    return msg
                }

                openRes.getOrThrow().use { transport ->
                    val session = HidppSession(transport, deviceIndex = HidppPacket.DIRECT_DEVICE_INDEX)
                    val sb = StringBuilder()

                    val ping = transport.probeHidppFraming(session)
                    if (ping.isSuccess) {
                        val v = ping.getOrThrow()
                        val line = "HID++ Ping 성공: 프로토콜 v${v.major}.${v.minor} (${transport.wireFraming.label})"
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
                    } else {
                        val line = "HID++ Ping 실패: ${ping.exceptionOrNull()?.message}"
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
                    }

                    val name = session.readDeviceName()
                    if (name.isSuccess) {
                        val line = "DEVICE_NAME(0x0005): ${name.getOrThrow()}"
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
                    }

                    val chFeat = session.resolveFeature(HidppFeatureId.CHANGE_HOST)
                    if (chFeat.isSuccess) {
                        val f = chFeat.getOrThrow()
                        val line = "CHANGE_HOST(0x1814): supported=${f.isSupported}, idx=0x%02X, ver=${f.featureVersion}".format(f.featureIndex)
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
                        if (f.isSupported) {
                            val hostInfo = session.getHostInfo()
                            if (hostInfo.isSuccess) {
                                val hi = hostInfo.getOrThrow()
                                val hLine = "현재 호스트(0x1814): ${hi.currentHostDisplayNumber} / 총 ${hi.hostCount}개 채널"
                                DiagnosticLogBus.log("BLE-DIAG", hLine)
                                sb.appendLine(hLine)
                            }
                        }
                    } else {
                        val line = "CHANGE_HOST(0x1814) 조회 실패: ${chFeat.exceptionOrNull()?.message}"
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
                    }

                    val hostsInfo = session.getHostsInfo()
                    if (hostsInfo.isSuccess) {
                        val hi = hostsInfo.getOrThrow()
                        val line = "HOSTS_INFO(0x1815): 현재 ${hi.currentHostIndex + 1} / 총 ${hi.hostCount}개 (cap=0x%02X)".format(hi.capabilityFlags)
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
                    }

                    val reprog = session.enumerateReprogControls()
                    if (reprog.isSuccess) {
                        val (featIdx, controls) = reprog.getOrThrow()
                        val hdr = "REPROG_CONTROLS_V4(0x1B04): idx=0x%02X, 총 ${controls.size}개 버튼".format(featIdx)
                        DiagnosticLogBus.log("BLE-DIAG", hdr)
                        sb.appendLine(hdr)
                        controls.forEach { c ->
                            val line = "  CID=${c.cidHex} task=0x%04X divert=${c.isDivertable} reprog=${c.isReprogrammable} virtual=${c.isVirtual}".format(c.taskId)
                            DiagnosticLogBus.log("BLE-DIAG", line)
                            sb.appendLine(line)
                        }
                    }

                    sb.toString().trim().ifEmpty { "BLE 진단 완료 (로그 참조)" }
                }
            } catch (t: Throwable) {
                val msg = "BLE 진단 예외(${t.javaClass.simpleName}): ${t.message}"
                DiagnosticLogBus.log("BLE-DIAG", msg)
                msg
            }
        }
    }
}

enum class BleFailureStage(val labelKo: String) {
    PERMISSION_DENIED("블루투스 권한 확인"),
    BLUETOOTH_OFF("블루투스 상태 확인"),
    GATT_CONNECT_FAILED("BLE GATT 연결"),
    GATT_SERVICES_FAILED("GATT 서비스 탐색"),
    NO_HIDPP_CHARACTERISTIC("HID++ 특성 탐색"),
    CCCD_SUBSCRIPTION_FAILED("알림(CCCD) 구독")
}

class BleOpenException(
    val stage: BleFailureStage,
    reason: String,
    val exposedServices: List<String> = emptyList()
) : IllegalStateException(reason)

class BleWriteRejectedException(
    val initiatedCode: Int,
    val callbackStatus: Int?,
    val writeType: Int,
    reason: String
) : IllegalStateException(reason)
