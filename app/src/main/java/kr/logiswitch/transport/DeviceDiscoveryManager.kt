package kr.logiswitch.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DeviceRole
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.TransportKind
import java.util.concurrent.ConcurrentHashMap

/**
 * Real-time peripheral detector combining:
 * 1) Android InputManager (live external mice & keyboards + vendorId 0x046D tagging)
 * 2) BluetoothManager GATT connected devices + ACL live tracker + BluetoothDevice.isConnected() reflection
 * 3) Logitech USB-C Bolt / Unifying receiver slots
 *
 * Filters out non-input Bluetooth devices (earbuds, car audio, watches, speakers) from the main list.
 */
object DeviceDiscoveryManager {
    private const val LOGITECH_VID = 0x046D

    private val LOGI_KEYWORDS = listOf(
        "MX", "LOGI", "ERGO", "LIFT", "PEBBLE", "K380", "K780", "M720", "MASTER", "KEYS", "ANYWHERE", "BOLT"
    )
    private val MOUSE_KEYWORDS = listOf(
        "MOUSE", "MASTER", "M720", "LIFT", "PEBBLE", "ANYWHERE", "ERGO", "TRACKBALL", "마우스"
    )
    private val KEYBOARD_KEYWORDS = listOf(
        "KEYBOARD", "KEY", "K380", "K780", "HANSUNG", "한무무", "GK", "키보드", "HHKB", "KEYCHRON", "REALFORCE"
    )
    private val PERIPHERAL_KEYWORDS = LOGI_KEYWORDS + MOUSE_KEYWORDS + KEYBOARD_KEYWORDS

    // Live ACL connection cache updated by BroadcastReceiver
    private val aclConnectedMap = ConcurrentHashMap<String, Boolean>()

    fun onAclConnectionChanged(address: String?, connected: Boolean) {
        if (address.isNullOrBlank()) return
        aclConnectedMap[address.uppercase()] = connected
    }

    private data class LiveInputInfo(
        val id: Int,
        val name: String,
        val vendorId: Int,
        val productId: Int,
        val role: DeviceRole,
        val isLogitech: Boolean
    )

    fun scan(context: Context): DeviceDiscoverySnapshot {
        val liveInputs = scanLiveExternalInputs(context)
        val usbDevices = UsbHidppTransport.scanPairedSlots(context).map { entry ->
            entry.copy(
                deviceRole = inferRoleFromName(entry.displayName, DeviceRole.MOUSE),
                isLogitech = true,
                isInputPeripheral = true,
                connected = true
            )
        }

        val matchedInputNames = mutableSetOf<String>()
        val btEntries = scanBluetoothDevices(context, liveInputs, matchedInputNames)

        // Include any live external InputDevice not already represented by Bluetooth or USB Bolt
        val extraLiveInputs = liveInputs
            .filter { inp ->
                val norm = normalizeName(inp.name)
                if (matchedInputNames.contains(norm)) return@filter false
                val alreadyInUsb = usbDevices.any { namesMatch(it.displayName, inp.name) }
                !alreadyInUsb
            }
            .map { inp ->
                LogiDeviceEntry(
                    id = "input:${inp.id}",
                    displayName = inp.name,
                    subtitle = if (inp.isLogitech) "Logitech · 실시간 연결됨" else "외부 ${inp.role.labelKo} · 실시간 연결됨",
                    transportKind = TransportKind.INPUT_LIVE,
                    deviceRole = inp.role,
                    isLogitech = inp.isLogitech,
                    isInputPeripheral = true,
                    connected = true
                )
            }

        val allPeripherals = (usbDevices + btEntries.filter { it.isInputPeripheral } + extraLiveInputs)
            .distinctBy { it.id }

        val comparator = compareByDescending<LogiDeviceEntry> { it.isLogitech }
            .thenBy { if (it.deviceRole == DeviceRole.MOUSE) 0 else if (it.deviceRole == DeviceRole.KEYBOARD) 1 else 2 }
            .thenBy { it.displayName.lowercase() }

        val connectedPeripherals = allPeripherals.filter { it.connected }.sortedWith(comparator)
        val disconnectedPeripherals = allPeripherals.filter { !it.connected }.sortedWith(comparator)
        val otherPaired = btEntries.filter { !it.isInputPeripheral }
            .sortedWith(compareByDescending<LogiDeviceEntry> { it.connected }.thenBy { it.displayName.lowercase() })

        return DeviceDiscoverySnapshot(
            connectedPeripherals = connectedPeripherals,
            disconnectedPeripherals = disconnectedPeripherals,
            otherPairedBluetooth = otherPaired
        )
    }

    private fun scanLiveExternalInputs(context: Context): List<LiveInputInfo> {
        val inputManager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return emptyList()
        val byNormName = LinkedHashMap<String, LiveInputInfo>()

        for (deviceId in inputManager.inputDeviceIds) {
            val dev = inputManager.getInputDevice(deviceId) ?: continue
            if (dev.isVirtual) continue
            val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                dev.isExternal
            } else {
                dev.vendorId != 0 || dev.productId != 0
            }
            if (!isExternal) continue

            val isMouse = dev.supportsSource(InputDevice.SOURCE_MOUSE) ||
                dev.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE)
            val isKeyboard = dev.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
                dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

            if (!isMouse && !isKeyboard) continue

            val rawName = dev.name?.trim().orEmpty()
            if (rawName.isEmpty()) continue

            val isLogi = dev.vendorId == LOGITECH_VID || containsAnyKeyword(rawName, LOGI_KEYWORDS)
            val role = when {
                isMouse && !isKeyboard -> DeviceRole.MOUSE
                isKeyboard && !isMouse -> DeviceRole.KEYBOARD
                else -> inferRoleFromName(rawName, DeviceRole.MOUSE)
            }

            val key = "${normalizeName(rawName)}:${role.name}"
            val existing = byNormName[key]
            if (existing == null || (isLogi && !existing.isLogitech)) {
                byNormName[key] = LiveInputInfo(
                    id = deviceId,
                    name = rawName,
                    vendorId = dev.vendorId,
                    productId = dev.productId,
                    role = role,
                    isLogitech = isLogi
                )
            }
        }
        return byNormName.values.toList()
    }

    @SuppressLint("MissingPermission")
    private fun scanBluetoothDevices(
        context: Context,
        liveInputs: List<LiveInputInfo>,
        matchedInputNames: MutableSet<String>
    ): List<LogiDeviceEntry> {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return emptyList()
        val adapter: BluetoothAdapter = manager.adapter ?: return emptyList()

        val gattConnectedAddrs = try {
            manager.getConnectedDevices(BluetoothProfile.GATT).map { it.address.uppercase() }.toSet()
        } catch (_: Throwable) {
            emptySet()
        }

        val bonded = try {
            adapter.bondedDevices?.toList().orEmpty()
        } catch (e: SecurityException) {
            DiagnosticLogBus.log("BLE", "블루투스 권한 부족으로 기기 목록 조회 실패: ${e.message}")
            return emptyList()
        }

        return bonded.map { dev ->
            val name = try {
                dev.name?.trim().takeIf { !it.isNullOrEmpty() } ?: "이름 없는 기기"
            } catch (_: SecurityException) {
                "이름 없는 기기"
            }
            val addrUpper = dev.address.uppercase()

            val matchedInput = liveInputs.firstOrNull { namesMatch(name, it.name) }
            if (matchedInput != null) {
                matchedInputNames += normalizeName(matchedInput.name)
            }

            val gattConnected = gattConnectedAddrs.contains(addrUpper)
            val reflectionConnected = isBluetoothDeviceConnected(dev)
            val aclState = aclConnectedMap[addrUpper]

            // Real-time connection determination:
            // Active InputDevice or GATT or OS isConnected() reflection or explicit ACL_CONNECTED
            val isConnected = when {
                matchedInput != null -> true
                gattConnected -> true
                reflectionConnected -> true
                aclState == true -> true
                else -> false
            }

            val majorClass = try {
                dev.bluetoothClass?.majorDeviceClass
            } catch (_: SecurityException) {
                null
            }
            val deviceClass = try {
                dev.bluetoothClass?.deviceClass
            } catch (_: SecurityException) {
                null
            }

            val isPeripheralClass = majorClass == BluetoothClass.Device.Major.PERIPHERAL
            val isKeywordPeripheral = containsAnyKeyword(name, PERIPHERAL_KEYWORDS)
            val isInputPeripheral = matchedInput != null || isPeripheralClass || isKeywordPeripheral

            val isLogitech = matchedInput?.isLogitech == true || containsAnyKeyword(name, LOGI_KEYWORDS)

            val role = matchedInput?.role ?: inferRoleFromBluetoothClass(deviceClass, name)

            val statusText = if (isConnected) "연결됨 (Bluetooth)" else "연결 대기 중"
            LogiDeviceEntry(
                id = "ble:${dev.address}",
                displayName = name,
                subtitle = "$statusText · ${dev.address}",
                transportKind = TransportKind.BLE,
                deviceRole = role,
                isLogitech = isLogitech,
                isInputPeripheral = isInputPeripheral,
                bleAddress = dev.address,
                connected = isConnected
            )
        }
    }

    private fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean = try {
        val method = device.javaClass.getMethod("isConnected")
        (method.invoke(device) as? Boolean) == true
    } catch (_: Throwable) {
        false
    }

    private fun inferRoleFromBluetoothClass(deviceClass: Int?, name: String): DeviceRole {
        if (deviceClass != null) {
            // Peripheral minor bits: 0x0540 = Keyboard, 0x0580 = Pointing (Mouse), 0x05C0 = Combo
            val isPointing = (deviceClass and 0x0580) == 0x0580
            val isKeyboard = (deviceClass and 0x0540) == 0x0540
            if (isPointing && !isKeyboard) return DeviceRole.MOUSE
            if (isKeyboard && !isPointing) return DeviceRole.KEYBOARD
        }
        return inferRoleFromName(name, DeviceRole.OTHER)
    }

    internal fun inferRoleFromName(name: String, fallback: DeviceRole = DeviceRole.OTHER): DeviceRole {
        val upper = name.uppercase()
        val mouseHit = MOUSE_KEYWORDS.any { upper.contains(it) }
        val kbHit = KEYBOARD_KEYWORDS.any { upper.contains(it) }
        return when {
            mouseHit && !kbHit -> DeviceRole.MOUSE
            kbHit && !mouseHit -> DeviceRole.KEYBOARD
            else -> fallback
        }
    }

    private fun containsAnyKeyword(name: String, keywords: List<String>): Boolean {
        val upper = name.uppercase()
        return keywords.any { upper.contains(it) }
    }

    private fun normalizeName(name: String): String {
        return name.lowercase().replace(Regex("[^a-z0-9가-힣]"), "")
    }

    private fun namesMatch(a: String, b: String): Boolean {
        val na = normalizeName(a)
        val nb = normalizeName(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        return na == nb || (na.length >= 4 && nb.contains(na)) || (nb.length >= 4 && na.contains(nb))
    }
}
