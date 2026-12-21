package kr.logiswitch.transport

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.TransportKind
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HidppTransport
import kr.logiswitch.engine.ReportType
import java.io.Closeable

/**
 * Transport B: Logitech USB-C Receiver (Logi Bolt 0xC548, Unifying 0xC52B, etc.) via Android USB Host API.
 */
class UsbHidppTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val hidInterface: UsbInterface,
    private val endpointIn: UsbEndpoint,
    private val endpointOut: UsbEndpoint?,
    override val transportName: String
) : HidppTransport, Closeable {

    override val preferredReportType: ReportType = ReportType.SHORT

    override fun send(packet: HidppPacket): Result<Unit> {
        val bytes = packet.toBytes()
        DiagnosticLogBus.log("USB-TX", "$transportName (${bytes.size}B): ${packet.toHexString()}")

        val sent = if (endpointOut != null) {
            connection.bulkTransfer(endpointOut, bytes, bytes.size, 1000)
        } else {
            // Standard USB HID Class SET_REPORT (Output Report = 0x02)
            val reportId = bytes[0].toInt() and 0xFF
            val wValue = (0x02 shl 8) or reportId
            connection.controlTransfer(
                0x21, // Host-to-device | Class | Interface
                0x09, // SET_REPORT
                wValue,
                hidInterface.id,
                bytes,
                bytes.size,
                1000
            )
        }

        return if (sent >= 0) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("USB 전송 실패 (ret=$sent)"))
        }
    }

    override fun receive(timeoutMs: Long): Result<HidppPacket?> {
        val buf = ByteArray(maxOf(endpointIn.maxPacketSize, 20))
        val read = connection.bulkTransfer(endpointIn, buf, buf.size, timeoutMs.toInt().coerceAtLeast(100))
        if (read <= 0) {
            return Result.success(null)
        }
        val slice = buf.copyOfRange(0, read)
        val hex = slice.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
        DiagnosticLogBus.log("USB-RX", "$transportName (${read}B): $hex")
        return HidppPacket.decode(slice)
    }

    override fun close() {
        try {
            connection.releaseInterface(hidInterface)
            connection.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val ACTION_USB_PERMISSION = "kr.logiswitch.USB_PERMISSION"
        const val LOGITECH_VID = 0x046D

        private val KNOWN_RECEIVERS = mapOf(
            0xC548 to "Logi Bolt Receiver",
            0xC52B to "Logitech Unifying Receiver",
            0xC52F to "Logitech Nano Receiver",
            0xC532 to "Logitech Unifying Receiver (C532)",
            0xC534 to "Logitech Nano Receiver (C534)",
            0xC539 to "Logitech Lightspeed Receiver"
        )

        fun listConnectedReceivers(context: Context): List<UsbDevice> {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
            return usbManager.deviceList.values.filter { it.vendorId == LOGITECH_VID }
        }

        fun describeReceiver(device: UsbDevice): String {
            val known = KNOWN_RECEIVERS[device.productId]
            return known ?: (device.productName ?: "Logitech USB (PID=0x%04X)".format(device.productId))
        }

        fun hasPermission(context: Context, device: UsbDevice): Boolean {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
            return usbManager.hasPermission(device)
        }

        fun requestPermission(context: Context, device: UsbDevice) {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
            val intent = Intent(ACTION_USB_PERMISSION).apply {
                setPackage(context.packageName)
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(context, device.deviceId, intent, flags)
            DiagnosticLogBus.log("USB", "USB 권한 요청: ${describeReceiver(device)} (${device.deviceName})")
            usbManager.requestPermission(device, pi)
        }

        fun open(context: Context, device: UsbDevice): Result<UsbHidppTransport> {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
                ?: return Result.failure(IllegalStateException("UsbManager를 사용할 수 없습니다."))
            if (!usbManager.hasPermission(device)) {
                return Result.failure(IllegalStateException("USB 접근 권한이 없습니다. 먼저 USB 권한을 허용해주세요."))
            }

            // Prefer vendor HID++ interface (usually protocol == 0, highest interface index with Interrupt IN)
            val hidInterfaces = (0 until device.interfaceCount)
                .map { device.getInterface(it) }
                .filter { it.interfaceClass == UsbConstants.USB_CLASS_HID }

            val chosenIface = hidInterfaces
                .sortedWith(
                    compareByDescending<UsbInterface> { it.interfaceProtocol == 0 }
                        .thenByDescending { it.id }
                )
                .firstOrNull { iface ->
                    (0 until iface.endpointCount).any { idx ->
                        val ep = iface.getEndpoint(idx)
                        ep.direction == UsbConstants.USB_DIR_IN && ep.type == UsbConstants.USB_ENDPOINT_XFER_INT
                    }
                } ?: return Result.failure(IllegalStateException("HID++ Interrupt IN 인터페이스를 찾지 못했습니다."))

            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until chosenIface.endpointCount) {
                val ep = chosenIface.getEndpoint(i)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_INT) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
                    if (ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
                }
            }
            val inEndpoint = epIn ?: return Result.failure(IllegalStateException("Interrupt IN 엔드포인트가 없습니다."))

            val conn = usbManager.openDevice(device)
                ?: return Result.failure(IllegalStateException("UsbManager.openDevice() 실패"))

            if (!conn.claimInterface(chosenIface, true)) {
                conn.close()
                return Result.failure(IllegalStateException("USB 인터페이스 클레임 실패 (iface=${chosenIface.id})"))
            }

            val label = "${describeReceiver(device)}[iface=${chosenIface.id}]"
            DiagnosticLogBus.log("USB", "수신기 연결 성공: $label (PID=0x%04X)".format(device.productId))
            return Result.success(
                UsbHidppTransport(
                    connection = conn,
                    hidInterface = chosenIface,
                    endpointIn = inEndpoint,
                    endpointOut = epOut,
                    transportName = label
                )
            )
        }

        /**
         * Scans paired slots 0x01..0x06 on all permitted Logitech USB receivers and returns discovered devices.
         */
        fun scanPairedSlots(context: Context, logWhenEmpty: Boolean = false): List<LogiDeviceEntry> {
            val receivers = listConnectedReceivers(context)
            if (receivers.isEmpty()) {
                if (logWhenEmpty) {
                    DiagnosticLogBus.log("USB", "연결된 Logitech USB 수신기(VID 0x046D)가 없습니다.")
                }
                return emptyList()
            }

            val discovered = mutableListOf<LogiDeviceEntry>()
            for (receiver in receivers) {
                val rName = describeReceiver(receiver)
                if (!hasPermission(context, receiver)) {
                    DiagnosticLogBus.log("USB", "$rName 감지됨 — USB 권한 미승인 (권한 요청 필요)")
                    continue
                }
                val openRes = open(context, receiver)
                if (openRes.isFailure) {
                    DiagnosticLogBus.log("USB", "$rName 오픈 실패: ${openRes.exceptionOrNull()?.message}")
                    continue
                }

                openRes.getOrThrow().use { transport ->
                    for (slot in 1..6) {
                        val session = HidppSession(transport, deviceIndex = slot, defaultTimeoutMs = 450L)
                        val ping = session.ping(timeoutMs = 350L)
                        if (ping.isFailure) continue

                        val devName = session.readDeviceName().getOrNull()?.takeIf { it.isNotBlank() }
                            ?: "Logitech 슬롯 #$slot"
                        val kind = session.readDeviceKind().getOrNull()?.labelKo ?: "기기"
                        val hostInfo = session.getHostInfo().getOrNull()
                        val hostStr = if (hostInfo != null) {
                            "현재 ${hostInfo.currentHostDisplayNumber}/${hostInfo.hostCount}번"
                        } else {
                            "호스트 정보 없음"
                        }
                        DiagnosticLogBus.log("USB", "슬롯 #$slot 발견: $devName ($kind, $hostStr)")
                        discovered += LogiDeviceEntry(
                            id = "usb:${receiver.deviceName}:slot:$slot",
                            displayName = devName,
                            subtitle = "$rName · 슬롯 #$slot · $kind · $hostStr",
                            transportKind = TransportKind.USB_RECEIVER,
                            usbDeviceName = receiver.deviceName,
                            usbSlotIndex = slot,
                            currentHostIndex = hostInfo?.currentHostIndex,
                            hostCount = hostInfo?.hostCount,
                            connected = true
                        )
                    }
                }
            }
            return discovered
        }
    }
}
