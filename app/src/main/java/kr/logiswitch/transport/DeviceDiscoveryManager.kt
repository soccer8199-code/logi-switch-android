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
 * 1) Android InputManager (live external mice & keyboards + descriptor-based dedup + VID 0x046D tagging)
 * 2) BluetoothManager GATT connected devices + ACL live tracker + BluetoothDevice.isConnected() reflection
 * 3) Logitech USB-C Bolt / Unifying receiver slots
 *
 * Key guarantees:
 * - Deduplicates same hardware identifier (MAC / InputDevice descriptor) while preserving distinct same-name devices (distinguished by MAC suffix).
 * - Prevents a single live InputDevice from falsely marking multiple same-name bonded MACs as connected.
 * - Separates tablet POGO cover keyboards & touchpads (e.g., Book Cover Keyboard, sec_touchpad_pogo) from external peripherals.
 * - Filters non-input Bluetooth devices (earbuds, cars, watches) out of the main screen.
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
    private val COVER_TOUCHPAD_KEYWORDS = listOf(
        "POGO", "BOOK COVER", "EF-DX", "EF-DT", "SEC_TOUCHPAD", "TOUCHPAD", "TRACKPAD", "COVER KEYBOARD", "SMART KEYBOARD"
    )
    private val PERIPHERAL_KEYWORDS = LOGI_KEYWORDS + MOUSE_KEYWORDS + KEYBOARD_KEYWORDS

    private val aclConnectedMap = ConcurrentHashMap<String, Boolean>()

    fun onAclConnectionChanged(address: String?, connected: Boolean) {
        if (address.isNullOrBlank()) return
        aclConnectedMap[address.uppercase()] = connected
    }

    internal data class RawLiveInput(
        val id: Int,
        val descriptor: String,
        val name: String,
        val vendorId: Int,
        val productId: Int,
        val role: DeviceRole,
        val isLogitech: Boolean,
        val isCoverOrTouchpad: Boolean
    )

    internal data class RawBondedBluetooth(
        val address: String,
        val name: String,
        val perMacBtConnected: Boolean,
        val isPeripheralClass: Boolean,
        val deviceClass: Int?
    )

    fun scan(context: Context): DeviceDiscoverySnapshot {
        val liveInputs = scanLiveExternalInputs(context)
        val usbDevices = UsbHidppTransport.scanPairedSlots(context).map { entry ->
            entry.copy(
                deviceRole = inferRoleFromName(entry.displayName, DeviceRole.MOUSE),
                isLogitech = true,
                isInputPeripheral = true,
                isCoverOrTouchpad = false,
                connected = true
            )
        }
        val rawBonded = scanRawBondedBluetooth(context)

        return mergeAndClassifyDevices(
            liveInputs = liveInputs,
            bondedBluetooth = rawBonded,
            usbDevices = usbDevices
        )
    }

    /**
     * Returns ONLY genuine external keyboards currently registered in Android [InputManager]
     * (never GATT/ACL-only Bluetooth entries, never cover/touchpad devices).
     */
    fun scanLiveExternalKeyboardNames(context: Context): List<String> {
        return scanLiveExternalInputs(context)
            .filter { !it.isCoverOrTouchpad && it.role == DeviceRole.KEYBOARD }
            .map { it.name }
            .distinct()
    }

    /**
     * Pure deterministic classification & identifier-based deduplication function (unit-testable on JVM).
     */
    internal fun mergeAndClassifyDevices(
        liveInputs: List<RawLiveInput>,
        bondedBluetooth: List<RawBondedBluetooth>,
        usbDevices: List<LogiDeviceEntry>
    ): DeviceDiscoverySnapshot {
        // 1. Deduplicate bonded BT records by normalized MAC address
        val uniqueBonded = LinkedHashMap<String, RawBondedBluetooth>()
        for (bt in bondedBluetooth) {
            val mac = bt.address.uppercase()
            val prev = uniqueBonded[mac]
            if (prev == null || (bt.perMacBtConnected && !prev.perMacBtConnected)) {
                uniqueBonded[mac] = bt.copy(address = mac)
            }
        }

        // 2. Deduplicate live InputDevices by hardware descriptor (same physical device exposes pointer + consumer keys)
        val uniqueInputs = LinkedHashMap<String, RawLiveInput>()
        for (inp in liveInputs) {
            val key = inp.descriptor.ifBlank { "id:${inp.id}" }
            val prev = uniqueInputs[key]
            if (prev == null || (inp.role == DeviceRole.MOUSE && prev.role != DeviceRole.MOUSE)) {
                uniqueInputs[key] = inp
            }
        }
        val dedupedInputs = uniqueInputs.values.toList()

        // 3. Match each live InputDevice to AT MOST ONE bonded Bluetooth device (1:1 matching)
        // Prefer bonded devices that ALREADY report perMacBtConnected == true!
        val bondedList = uniqueBonded.values.toList()
        val matchedInputByMac = HashMap<String, RawLiveInput>()
        val consumedInputKeys = HashSet<String>()

        for (inp in dedupedInputs) {
            if (inp.isCoverOrTouchpad) continue
            val inpKey = inp.descriptor.ifBlank { "id:${inp.id}" }

            // First try matching against bonded devices already connected via BT stack
            val connectedCandidates = bondedList.filter { bt ->
                bt.perMacBtConnected && !matchedInputByMac.containsKey(bt.address) && namesMatch(bt.name, inp.name)
            }
            val chosenBt = connectedCandidates.firstOrNull() ?: run {
                // Fallback: if no per-MAC BT signal was reported, match ONLY if unambiguous (or pick first unmatched)
                val fallbackCandidates = bondedList.filter { bt ->
                    !matchedInputByMac.containsKey(bt.address) && namesMatch(bt.name, inp.name)
                }
                fallbackCandidates.firstOrNull()
            }

            if (chosenBt != null) {
                matchedInputByMac[chosenBt.address] = inp
                consumedInputKeys += inpKey
            }
        }

        // Detect duplicate names among distinct MACs so we can show MAC suffix for clarity
        val nameCounts = bondedList.groupingBy { normalizeName(it.name) }.eachCount()

        val btEntries = bondedList.map { bt ->
            val matchedInput = matchedInputByMac[bt.address]
            val isConnected = bt.perMacBtConnected || matchedInput != null
            val isCover = isCoverOrTouchpadName(bt.name) || matchedInput?.isCoverOrTouchpad == true
            val isKeywordPeripheral = containsAnyKeyword(bt.name, PERIPHERAL_KEYWORDS)
            val isInputPeripheral = matchedInput != null || bt.isPeripheralClass || isKeywordPeripheral
            val isLogitech = matchedInput?.isLogitech == true || containsAnyKeyword(bt.name, LOGI_KEYWORDS)

            val role = when {
                isCover -> inferCoverRole(bt.name)
                matchedInput != null -> matchedInput.role
                else -> inferRoleFromBluetoothClass(bt.deviceClass, bt.name)
            }

            val hasDuplicateName = (nameCounts[normalizeName(bt.name)] ?: 0) > 1
            val macSuffix = if (hasDuplicateName && bt.address.length >= 5) {
                bt.address.takeLast(5)
            } else {
                null
            }

            val statusText = if (isConnected) "연결됨 (Bluetooth)" else "연결 대기 중"
            LogiDeviceEntry(
                id = "ble:${bt.address}",
                displayName = bt.name,
                subtitle = statusText,
                transportKind = TransportKind.BLE,
                deviceRole = role,
                isLogitech = isLogitech,
                isInputPeripheral = isInputPeripheral,
                isCoverOrTouchpad = isCover,
                macSuffix = macSuffix,
                bleAddress = bt.address,
                connected = isConnected,
                btConfirmedConnected = bt.perMacBtConnected
            )
        }

        // 4. Add remaining live InputDevices (POGO cover keyboards/touchpads or wired/dongle inputs not in BT/USB Bolt)
        val extraLiveEntries = dedupedInputs.mapNotNull { inp ->
            val inpKey = inp.descriptor.ifBlank { "id:${inp.id}" }
            if (consumedInputKeys.contains(inpKey)) return@mapNotNull null
            if (usbDevices.any { namesMatch(it.displayName, inp.name) }) return@mapNotNull null

            val role = if (inp.isCoverOrTouchpad) inferCoverRole(inp.name) else inp.role
            val subtitle = when {
                inp.isCoverOrTouchpad -> "태블릿 커버 / 내장 입력장치 · 연결됨"
                inp.isLogitech -> "Logitech · 실시간 연결됨"
                else -> "외부 ${role.labelKo} · 실시간 연결됨"
            }

            LogiDeviceEntry(
                id = "input:$inpKey",
                displayName = inp.name,
                subtitle = subtitle,
                transportKind = TransportKind.INPUT_LIVE,
                deviceRole = role,
                isLogitech = inp.isLogitech,
                isInputPeripheral = true,
                isCoverOrTouchpad = inp.isCoverOrTouchpad,
                connected = true
            )
        }

        val allCombined = (usbDevices + btEntries + extraLiveEntries).distinctBy { it.id }

        val comparator = compareByDescending<LogiDeviceEntry> { it.isLogitech }
            .thenBy {
                when (it.deviceRole) {
                    DeviceRole.MOUSE -> 0
                    DeviceRole.KEYBOARD -> 1
                    else -> 2
                }
            }
            .thenBy { it.displayName.lowercase() }
            .thenBy { it.bleAddress.orEmpty() }

        val coverAndTouchpad = allCombined
            .filter { it.isCoverOrTouchpad && it.connected }
            .sortedBy { it.displayName.lowercase() }

        val externalPeripherals = allCombined
            .filter { it.isInputPeripheral && !it.isCoverOrTouchpad }

        val connectedPeripherals = externalPeripherals.filter { it.connected }.sortedWith(comparator)
        val disconnectedPeripherals = externalPeripherals.filter { !it.connected }.sortedWith(comparator)
        val otherPaired = allCombined
            .filter { !it.isInputPeripheral && !it.isCoverOrTouchpad }
            .sortedWith(compareByDescending<LogiDeviceEntry> { it.connected }.thenBy { it.displayName.lowercase() })

        return DeviceDiscoverySnapshot(
            connectedPeripherals = connectedPeripherals,
            disconnectedPeripherals = disconnectedPeripherals,
            coverAndTouchpadDevices = coverAndTouchpad,
            otherPairedBluetooth = otherPaired
        )
    }

    private fun scanLiveExternalInputs(context: Context): List<RawLiveInput> {
        val inputManager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return emptyList()
        val list = mutableListOf<RawLiveInput>()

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
            val isTouchpad = dev.supportsSource(InputDevice.SOURCE_TOUCHPAD)
            val isKeyboard = dev.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
                dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

            if (!isMouse && !isKeyboard && !isTouchpad) continue

            val rawName = dev.name?.trim().orEmpty()
            if (rawName.isEmpty()) continue

            val isCover = isCoverOrTouchpadName(rawName) || (isTouchpad && !isMouse)
            val isLogi = !isCover && (dev.vendorId == LOGITECH_VID || containsAnyKeyword(rawName, LOGI_KEYWORDS))
            val role = when {
                isCover -> inferCoverRole(rawName)
                isMouse && !isKeyboard -> DeviceRole.MOUSE
                isKeyboard && !isMouse -> DeviceRole.KEYBOARD
                else -> inferRoleFromName(rawName, DeviceRole.MOUSE)
            }

            list += RawLiveInput(
                id = deviceId,
                descriptor = dev.descriptor?.trim().orEmpty(),
                name = rawName,
                vendorId = dev.vendorId,
                productId = dev.productId,
                role = role,
                isLogitech = isLogi,
                isCoverOrTouchpad = isCover
            )
        }
        return list
    }

    @SuppressLint("MissingPermission")
    private fun scanRawBondedBluetooth(context: Context): List<RawBondedBluetooth> {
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
            val gattConnected = gattConnectedAddrs.contains(addrUpper)
            val reflectionConnected = isBluetoothDeviceConnected(dev)
            val aclState = aclConnectedMap[addrUpper]
            val perMacConnected = gattConnected || reflectionConnected || (aclState == true)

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

            RawBondedBluetooth(
                address = addrUpper,
                name = name,
                perMacBtConnected = perMacConnected,
                isPeripheralClass = majorClass == BluetoothClass.Device.Major.PERIPHERAL,
                deviceClass = deviceClass
            )
        }
    }

    private fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean = try {
        val method = device.javaClass.getMethod("isConnected")
        (method.invoke(device) as? Boolean) == true
    } catch (_: Throwable) {
        false
    }

    fun isLogitechDeviceName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        if (isCoverOrTouchpadName(name)) return false
        return containsAnyKeyword(name, LOGI_KEYWORDS)
    }

    internal fun isCoverOrTouchpadName(name: String): Boolean {
        val upper = name.uppercase()
        return COVER_TOUCHPAD_KEYWORDS.any { upper.contains(it) }
    }

    private fun inferCoverRole(name: String): DeviceRole {
        val upper = name.uppercase()
        return if (upper.contains("TOUCHPAD") || upper.contains("TRACKPAD")) {
            DeviceRole.TOUCHPAD
        } else {
            DeviceRole.COVER_KEYBOARD
        }
    }

    private fun inferRoleFromBluetoothClass(deviceClass: Int?, name: String): DeviceRole {
        if (deviceClass != null) {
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
