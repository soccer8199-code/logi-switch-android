package kr.logiswitch

import kr.logiswitch.data.DeviceRole
import kr.logiswitch.transport.DeviceDiscoveryManager
import kr.logiswitch.transport.DeviceDiscoveryManager.RawBondedBluetooth
import kr.logiswitch.transport.DeviceDiscoveryManager.RawLiveInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDiscoveryManagerTest {

    @Test
    fun mergesSameMacAndPreventsSingleInputFromMarkingTwoDistinctSameNameMacsConnected() {
        val liveInputs = listOf(
            // Single physical keyboard exposing two InputDevice nodes with the SAME hardware descriptor
            RawLiveInput(
                id = 10,
                descriptor = "desc-bt50-hw-1",
                name = "BT5.0Keyboard",
                vendorId = 0x1234,
                productId = 0x5678,
                role = DeviceRole.KEYBOARD,
                isLogitech = false,
                isCoverOrTouchpad = false
            ),
            RawLiveInput(
                id = 11,
                descriptor = "desc-bt50-hw-1",
                name = "BT5.0Keyboard",
                vendorId = 0x1234,
                productId = 0x5678,
                role = DeviceRole.KEYBOARD,
                isLogitech = false,
                isCoverOrTouchpad = false
            )
        )

        val bonded = listOf(
            // Active MAC (connected via BT stack)
            RawBondedBluetooth(
                address = "AA:BB:CC:DD:EE:01",
                name = "BT5.0Keyboard",
                perMacBtConnected = true,
                isPeripheralClass = true,
                deviceClass = 0x0540
            ),
            // Duplicate record of the SAME MAC (must be merged into 1)
            RawBondedBluetooth(
                address = "aa:bb:cc:dd:ee:01",
                name = "BT5.0Keyboard",
                perMacBtConnected = false,
                isPeripheralClass = true,
                deviceClass = 0x0540
            ),
            // Distinct second MAC with the same name (e.g., second Easy-Switch slot or second keyboard)
            RawBondedBluetooth(
                address = "AA:BB:CC:DD:EE:02",
                name = "BT5.0Keyboard",
                perMacBtConnected = false,
                isPeripheralClass = true,
                deviceClass = 0x0540
            )
        )

        val snapshot = DeviceDiscoveryManager.mergeAndClassifyDevices(
            liveInputs = liveInputs,
            bondedBluetooth = bonded,
            usbDevices = emptyList()
        )

        // Only ONE BT5.0Keyboard should be in connectedPeripherals
        assertEquals(1, snapshot.connectedPeripherals.size)
        assertEquals("ble:AA:BB:CC:DD:EE:01", snapshot.connectedPeripherals.first().id)
        assertEquals("EE:01", snapshot.connectedPeripherals.first().macSuffix)

        // The second distinct MAC is preserved in disconnectedPeripherals with its own MAC suffix
        assertEquals(1, snapshot.disconnectedPeripherals.size)
        assertEquals("ble:AA:BB:CC:DD:EE:02", snapshot.disconnectedPeripherals.first().id)
        assertEquals("EE:02", snapshot.disconnectedPeripherals.first().macSuffix)
    }

    @Test
    fun separatesBookCoverAndTouchpadAndFiltersNonInputDevices() {
        val liveInputs = listOf(
            RawLiveInput(
                id = 1,
                descriptor = "desc-mx4",
                name = "MX Master 4",
                vendorId = 0x046D,
                productId = 0xB034,
                role = DeviceRole.MOUSE,
                isLogitech = true,
                isCoverOrTouchpad = false
            ),
            RawLiveInput(
                id = 2,
                descriptor = "desc-pogo-tp",
                name = "sec_touchpad_pogo",
                vendorId = 0x04E8,
                productId = 0xA001,
                role = DeviceRole.TOUCHPAD,
                isLogitech = false,
                isCoverOrTouchpad = true
            ),
            RawLiveInput(
                id = 3,
                descriptor = "desc-book-cover",
                name = "Book Cover Keyboard (EF-DX925)",
                vendorId = 0x04E8,
                productId = 0xA002,
                role = DeviceRole.COVER_KEYBOARD,
                isLogitech = false,
                isCoverOrTouchpad = true
            )
        )

        val bonded = listOf(
            RawBondedBluetooth(
                address = "11:22:33:44:55:66",
                name = "MX Master 4",
                perMacBtConnected = true,
                isPeripheralClass = true,
                deviceClass = 0x0580
            ),
            RawBondedBluetooth(
                address = "77:88:99:AA:BB:CC",
                name = "Galaxy Buds3 Pro",
                perMacBtConnected = true,
                isPeripheralClass = false,
                deviceClass = 0x0404
            )
        )

        val snapshot = DeviceDiscoveryManager.mergeAndClassifyDevices(
            liveInputs = liveInputs,
            bondedBluetooth = bonded,
            usbDevices = emptyList()
        )

        // Only MX Master 4 in connected external peripherals (no duplicate, no cover/touchpad, no earbuds)
        assertEquals(1, snapshot.connectedPeripherals.size)
        assertEquals("MX Master 4", snapshot.connectedPeripherals.first().displayName)
        assertNull(snapshot.connectedPeripherals.first().macSuffix)
        assertTrue(snapshot.connectedPeripherals.first().isLogitech)

        // Book Cover Keyboard and sec_touchpad_pogo separated cleanly
        assertEquals(2, snapshot.coverAndTouchpadDevices.size)
        assertTrue(snapshot.coverAndTouchpadDevices.all { it.isCoverOrTouchpad })

        // Earbuds filtered out of main list into otherPairedBluetooth
        assertEquals(1, snapshot.otherPairedBluetooth.size)
        assertEquals("Galaxy Buds3 Pro", snapshot.otherPairedBluetooth.first().displayName)
        assertFalse(snapshot.otherPairedBluetooth.first().isInputPeripheral)
    }

    @Test
    fun coverAndTouchpadKeywordDetectionWorks() {
        assertTrue(DeviceDiscoveryManager.isCoverOrTouchpadName("sec_touchpad_pogo"))
        assertTrue(DeviceDiscoveryManager.isCoverOrTouchpadName("Book Cover Keyboard (EF-DX925)"))
        assertFalse(DeviceDiscoveryManager.isCoverOrTouchpadName("MX Master 4"))
        assertFalse(DeviceDiscoveryManager.isCoverOrTouchpadName("BT5.0Keyboard"))
    }
}
