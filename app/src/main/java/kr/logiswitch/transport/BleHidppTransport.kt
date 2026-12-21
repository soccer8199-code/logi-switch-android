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
        BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION -> "GATT_INSUFFICIENT_ENCRYPTION(15) - 암호화 필요"
        8 -> "GATT_CONN_TIMEOUT(8) - 연결 시간 초과"
        19 -> "GATT_CONN_TERMINATE_PEER_USER(19) - 기기가 연결 종료 (호스트 전환 또는 슬립)"
        22 -> "GATT_CONN_TERMINATE_LOCAL_HOST(22) - 로컬 호스트 연결 종료"
        133 -> "GATT_ERROR(133) - 안드로이드 BLE 스택 일반 오류 (재시도 또는 재연결 필요)"
        BluetoothGatt.GATT_FAILURE -> "GATT_FAILURE(257)"
        else -> "GATT_STATUS($status)"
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
    @Volatile var stripReportId: Boolean,
    val isVendorService: Boolean,
    val exposedServiceUuids: List<String>,
    private val callback: InternalGattCallback,
    override val transportName: String
) : HidppTransport, Closeable {

    override val preferredReportType: ReportType = ReportType.LONG

    /**
     * Probes HID++ Root Ping using the initial framing (19B without Report ID for BLE)
     * and automatically retries once with the alternate framing (20B with Report ID) on timeout.
     */
    fun probeHidppFraming(session: HidppSession): Result<kr.logiswitch.engine.ProtocolVersionInfo> {
        val firstLabel = if (stripReportId) "19B(ReportID 제외)" else "20B(ReportID 포함)"
        DiagnosticLogBus.log("BLE-HID++", "$transportName Ping 시도 #1 [$firstLabel]")
        val first = session.ping(timeoutMs = 1200L)
        if (first.isSuccess) {
            val v = first.getOrThrow()
            DiagnosticLogBus.log("BLE-HID++", "$transportName Ping 성공 [$firstLabel]: HID++ v${v.major}.${v.minor}")
            return first
        }

        // Flip framing once and retry (handles both 19B and 20B Logitech BLE firmwares)
        stripReportId = !stripReportId
        val secondLabel = if (stripReportId) "19B(ReportID 제외)" else "20B(ReportID 포함)"
        DiagnosticLogBus.log(
            "BLE-HID++",
            "$transportName Ping #1 실패(${first.exceptionOrNull()?.message}) → 포맷 전환 재시도 #2 [$secondLabel]"
        )
        val second = session.ping(timeoutMs = 1200L)
        if (second.isSuccess) {
            val v = second.getOrThrow()
            DiagnosticLogBus.log("BLE-HID++", "$transportName Ping 성공 [$secondLabel]: HID++ v${v.major}.${v.minor}")
            return second
        }
        DiagnosticLogBus.log("BLE-HID++", "$transportName Ping #2 실패: ${second.exceptionOrNull()?.message}")
        return second
    }

    override fun send(packet: HidppPacket): Result<Unit> {
        val bytes = if (stripReportId) packet.toBytesWithoutReportId() else packet.toBytes()
        return callback.writeCharacteristicBlocking(gatt, txChar, bytes, 1500L)
    }

    override fun receive(timeoutMs: Long): Result<HidppPacket?> {
        val raw = callback.incomingQueue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: return Result.success(null)
        return if (stripReportId) {
            // Try decoding with Report ID first in case device includes it; otherwise prepend LONG/SHORT
            HidppPacket.decode(raw).recoverCatching {
                val type = if (raw.size >= 19) ReportType.LONG else ReportType.SHORT
                HidppPacket.decodeWithoutReportId(type, raw).getOrThrow()
            }
        } else {
            HidppPacket.decode(raw)
        }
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

        val incomingQueue = LinkedBlockingQueue<ByteArray>()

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
            incomingQueue.offer(value.copyOf())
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
            descWriteLatch?.countDown()
        }

        @SuppressLint("MissingPermission")
        fun readDescriptorBlocking(gatt: BluetoothGatt, desc: BluetoothGattDescriptor, timeoutMs: Long): ByteArray? {
            return try {
                lastDescReadValue = null
                descReadLatch = CountDownLatch(1)
                val ok = gatt.readDescriptor(desc)
                if (!ok) return null
                descReadLatch?.await(timeoutMs, TimeUnit.MILLISECONDS)
                lastDescReadValue
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE", "$deviceLabel readDescriptor 예외(${t.javaClass.simpleName}): ${t.message}")
                null
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        fun enableNotificationsBlocking(
            gatt: BluetoothGatt,
            char: BluetoothGattCharacteristic,
            timeoutMs: Long
        ): Boolean {
            return try {
                gatt.setCharacteristicNotification(char, true)
                val cccd = char.getDescriptor(BleUuidCatalog.DESC_CCCD) ?: return true
                descWriteLatch = CountDownLatch(1)
                val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                        BluetoothGatt.GATT_SUCCESS
                } else {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(cccd)
                }
                if (!initiated) return false
                descWriteLatch?.await(timeoutMs, TimeUnit.MILLISECONDS) ?: false
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE", "$deviceLabel enableNotifications 예외(${t.javaClass.simpleName}): ${t.message}")
                false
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
                val hex = bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                DiagnosticLogBus.log("BLE-TX", "$deviceLabel [${char.uuid}] (${bytes.size}B): $hex")

                val writeType = if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                }

                writeLatch = CountDownLatch(1)
                lastWriteStatus.set(-1)

                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(char, bytes, writeType) == BluetoothGatt.GATT_SUCCESS
                } else {
                    char.writeType = writeType
                    char.value = bytes
                    gatt.writeCharacteristic(char)
                }

                if (!started) {
                    return Result.failure(
                        IllegalStateException("BluetoothGatt.writeCharacteristic() 호출 거부됨")
                    )
                }

                val completed = writeLatch?.await(timeoutMs, TimeUnit.MILLISECONDS) ?: false
                if (!completed) {
                    return Result.failure(IllegalStateException("BLE Write 콜백 타임아웃 (${timeoutMs}ms)"))
                }
                val st = lastWriteStatus.get()
                if (st == BluetoothGatt.GATT_SUCCESS) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("BLE Write 오류: ${BleUuidCatalog.describeGattStatus(st)}"))
                }
            } catch (t: Throwable) {
                DiagnosticLogBus.log("BLE-TX", "$deviceLabel writeCharacteristic 예외(${t.javaClass.simpleName}): ${t.message}")
                Result.failure(IllegalStateException("BLE Write 예외(${t.javaClass.simpleName}): ${t.message}", t))
            }
        }
    }

    companion object {
        private val LOGI_KEYWORDS = listOf("MX", "LOGI", "ERGO", "LIFT", "PEBBLE", "K380", "K780", "M720", "MASTER", "KEYS", "ANYWHERE")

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

                var vendorHidppChar: BluetoothGattCharacteristic? = null
                var hogpHidppTxChar: BluetoothGattCharacteristic? = null
                var hogpHidppRxChar: BluetoothGattCharacteristic? = null
                var hasHogpService = false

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

                for (svc in servicesSnapshot) {
                    if (svc.uuid == BleUuidCatalog.SERVICE_HID) hasHogpService = true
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
                        val shouldReadRef = refDesc != null && (
                            dumpAllServices ||
                                (svc.uuid == BleUuidCatalog.SERVICE_HID && ch.uuid == BleUuidCatalog.CHAR_HID_REPORT)
                            )
                        if (shouldReadRef && refDesc != null) {
                            val refVal = cb.readDescriptorBlocking(gatt, refDesc, 600L)
                            if (refVal != null && refVal.size >= 2) {
                                val reportId = refVal[0].toInt() and 0xFF
                                val reportType = refVal[1].toInt() and 0xFF
                                refSummary = " [ReportRef id=0x%02X, type=%d]".format(reportId, reportType)
                                if (svc.uuid == BleUuidCatalog.SERVICE_HID &&
                                    ch.uuid == BleUuidCatalog.CHAR_HID_REPORT &&
                                    (reportId == 0x11 || reportId == 0x10)
                                ) {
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

                        if (svc.uuid == BleUuidCatalog.SERVICE_LOGI_VENDOR_HIDPP &&
                            ch.uuid == BleUuidCatalog.CHAR_LOGI_VENDOR_HIDPP
                        ) {
                            vendorHidppChar = ch
                        } else if (svc.uuid == BleUuidCatalog.SERVICE_HID &&
                            ch.uuid == BleUuidCatalog.CHAR_HID_REPORT &&
                            hogpHidppTxChar == null &&
                            ((ch.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0)
                        ) {
                            hogpHidppTxChar = ch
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
                DiagnosticLogBus.log(
                    "BLE-DIAG",
                    "선택된 HID++ 특성: tx=${chosen.uuid}, rx=${notifyChar.uuid} (${if (isVendor) "Logitech Vendor HID++" else "HOGP Report 0x2A4D"})"
                )
                val notifyOk = cb.enableNotificationsBlocking(gatt, notifyChar, 1000L)
                DiagnosticLogBus.log("BLE-DIAG", "알림(CCCD) 구독 결과: $notifyOk")
                if (notifyChar != chosen) {
                    cb.enableNotificationsBlocking(gatt, chosen, 600L)
                }

                Result.success(
                    BleHidppTransport(
                        gatt = gatt,
                        txChar = chosen,
                        stripReportId = true,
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
                        val line = "HID++ Ping 성공: 프로토콜 v${v.major}.${v.minor} (${if (transport.stripReportId) "19B" else "20B"})"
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
                                val hLine = "현재 호스트: ${hi.currentHostDisplayNumber} / 총 ${hi.hostCount}개 채널"
                                DiagnosticLogBus.log("BLE-DIAG", hLine)
                                sb.appendLine(hLine)
                            }
                        }
                    } else {
                        val line = "CHANGE_HOST(0x1814) 조회 실패: ${chFeat.exceptionOrNull()?.message}"
                        DiagnosticLogBus.log("BLE-DIAG", line)
                        sb.appendLine(line)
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
    NO_HIDPP_CHARACTERISTIC("HID++ 특성 탐색")
}

class BleOpenException(
    val stage: BleFailureStage,
    reason: String,
    val exposedServices: List<String> = emptyList()
) : IllegalStateException(reason)
