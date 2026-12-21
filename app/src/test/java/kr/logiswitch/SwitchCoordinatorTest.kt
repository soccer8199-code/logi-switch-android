package kr.logiswitch

import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DeviceRole
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.TransportKind
import kr.logiswitch.transport.SwitchCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchCoordinatorTest {

    private fun bleEntry(
        mac: String,
        name: String,
        isLogi: Boolean,
        connected: Boolean,
        btConfirmed: Boolean = false
    ) = LogiDeviceEntry(
        id = "ble:$mac",
        displayName = name,
        subtitle = if (connected) "연결됨 (Bluetooth)" else "연결 대기 중",
        transportKind = TransportKind.BLE,
        deviceRole = DeviceRole.MOUSE,
        isLogitech = isLogi,
        isInputPeripheral = true,
        bleAddress = mac,
        connected = connected,
        btConfirmedConnected = btConfirmed
    )

    @Test
    fun selectsConnectedMxMaster4OverBleWithoutUsbAndExcludesWaitingDevices() {
        val connectedMx4 = bleEntry("AA:BB:CC:00:00:01", "MX Master 4", isLogi = true, connected = true, btConfirmed = false)
        val connectedBtKb = bleEntry("AA:BB:CC:00:00:02", "BT5.0Keyboard", isLogi = false, connected = true, btConfirmed = true)
        val waitingMx4 = bleEntry("AA:BB:CC:00:00:03", "MX Master 4", isLogi = true, connected = false)
        val waitingMx3s = bleEntry("AA:BB:CC:00:00:04", "MX Master 3S", isLogi = true, connected = false)
        val waitingPebble = bleEntry("AA:BB:CC:00:00:05", "Logitech Pebble", isLogi = true, connected = false)

        val snapshot = DeviceDiscoverySnapshot(
            connectedPeripherals = listOf(connectedMx4, connectedBtKb),
            disconnectedPeripherals = listOf(waitingMx4, waitingMx3s, waitingPebble)
        )

        val targets = SwitchCoordinator.selectTargets(
            snapshot = snapshot,
            primaryDeviceId = waitingMx3s.id, // even if stale primary pointed to a waiting device
            selectedGroupIds = setOf(waitingPebble.id, waitingMx3s.id),
            useGroup = false
        )

        assertEquals(1, targets.size)
        assertEquals(connectedMx4.id, targets.first().id)

        // Fallback candidates include ONLY the same-name MX Master 4 when per-MAC BT wasn't confirmed
        val fallbacks = SwitchCoordinator.selectSameNameBleFallbackCandidates(snapshot, connectedMx4)
        assertEquals(listOf(connectedMx4.id, waitingMx4.id), fallbacks.map { it.id })
        assertFalse(fallbacks.any { it.displayName == "MX Master 3S" || it.displayName == "Logitech Pebble" })
    }

    @Test
    fun confirmedPerMacBtDoesNotFallBackToWaitingSameNameDevice() {
        val confirmedMx4 = bleEntry("AA:BB:CC:00:00:01", "MX Master 4", isLogi = true, connected = true, btConfirmed = true)
        val waitingMx4 = bleEntry("AA:BB:CC:00:00:03", "MX Master 4", isLogi = true, connected = false)
        val snapshot = DeviceDiscoverySnapshot(
            connectedPeripherals = listOf(confirmedMx4),
            disconnectedPeripherals = listOf(waitingMx4)
        )

        val fallbacks = SwitchCoordinator.selectSameNameBleFallbackCandidates(snapshot, confirmedMx4)
        assertEquals(listOf(confirmedMx4.id), fallbacks.map { it.id })
    }

    @Test
    fun diagnosticLogBusRedactsMacAndUsbPaths() {
        val raw = "BLE(MX Master 4 (AA:BB:CC:DD:EE:FF)) /dev/bus/usb/001/002"
        val clean = DiagnosticLogBus.redactIdentifiers(raw)
        assertFalse(clean.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(clean.contains("/dev/bus/usb/001/002"))
        assertTrue(clean.contains("[BLE-ID]"))
        assertTrue(clean.contains("[USB-DEV]"))
    }
}
