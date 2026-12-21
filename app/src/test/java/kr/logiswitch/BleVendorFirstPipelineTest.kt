package kr.logiswitch

import android.view.KeyEvent
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.engine.HidppPacket
import kr.logiswitch.engine.HidppSession
import kr.logiswitch.engine.HidppTimeoutException
import kr.logiswitch.engine.HidppTransport
import kr.logiswitch.engine.ReportType
import kr.logiswitch.service.KeyRemapRouter
import kr.logiswitch.transport.BleHidppTransport
import kr.logiswitch.transport.BleUuidCatalog
import kr.logiswitch.transport.BleWriteRejectedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BleVendorFirstPipelineTest {

    @Test
    fun vendorServicePresentSkipsRestrictedHogpDescriptorRead() {
        // Exact Tab S9 Ultra MX Master 4 discovered service list: 1800, 1801, 180A, 180F, 1812, FD72, 00010000
        val tabS9Services = listOf(
            BleUuidCatalog.SERVICE_GENERIC_ACCESS,
            BleUuidCatalog.SERVICE_GENERIC_ATTR,
            BleUuidCatalog.SERVICE_DEVICE_INFO,
            BleUuidCatalog.SERVICE_BATTERY,
            BleUuidCatalog.SERVICE_HID,
            UUID.fromString("0000fd72-0000-1000-8000-00805f9b34fb"),
            BleUuidCatalog.SERVICE_LOGI_VENDOR_HIDPP
        )

        // With Vendor HID++ present, HOGP(0x1812) descriptor read MUST be skipped
        assertTrue(BleHidppTransport.shouldSkipHogpDescriptorRead(tabS9Services))

        // Without Vendor HID++, HOGP fallback path may inspect 0x1812
        val hogpOnlyServices = tabS9Services.filter { it != BleUuidCatalog.SERVICE_LOGI_VENDOR_HIDPP }
        assertFalse(BleHidppTransport.shouldSkipHogpDescriptorRead(hogpOnlyServices))
    }

    @Test
    fun writeRejectionDoesNotTriggerFramingRetryOrMisleadingTimeout() {
        val busyErr = BleWriteRejectedException(
            initiatedCode = 201,
            callbackStatus = null,
            writeType = 2,
            reason = "writeCharacteristic 즉시 거부: return=ERROR_GATT_WRITE_REQUEST_BUSY(201)"
        )
        assertFalse(
            "Local GATT write rejection must NOT retry alternate framing",
            BleHidppTransport.shouldRetryAlternateFraming(busyErr)
        )

        val timeoutErr = HidppTimeoutException("Timed out waiting for reply")
        assertTrue(
            "Device response timeout after successful write MAY retry alternate framing",
            BleHidppTransport.shouldRetryAlternateFraming(timeoutErr)
        )

        // Verify HidppSession.ping() propagates BleWriteRejectedException directly (not wrapped as timeout)
        var sendCount = 0
        val rejectingTransport = object : HidppTransport {
            override val transportName = "MockRejectingBLE"
            override val preferredReportType = ReportType.LONG
            override fun send(packet: HidppPacket): Result<Unit> {
                sendCount++
                return Result.failure(busyErr)
            }
            override fun receive(timeoutMs: Long): Result<HidppPacket?> = Result.success(null)
        }
        val session = HidppSession(rejectingTransport)
        val pingRes = session.ping(timeoutMs = 100L)
        assertTrue(pingRes.isFailure)
        assertTrue(pingRes.exceptionOrNull() is BleWriteRejectedException)
        assertEquals(1, sendCount)
        assertEquals("ERROR_GATT_WRITE_REQUEST_BUSY(201)", BleUuidCatalog.describeBluetoothStatusCode(201))
        assertEquals("ERROR_GATT_WRITE_NOT_ALLOWED(200)", BleUuidCatalog.describeBluetoothStatusCode(200))
    }

    @Test
    fun unmappedAltAndCtrlKeysPassThroughWithoutFalseRemapWhileMappedKeysDispatch() {
        DiagnosticLogBus.resetInMemoryForTest()
        var switchCalls = 0
        val router = KeyRemapRouter(
            isRemapEnabled = { true },
            getActionForKeyCode = { code ->
                if (code == KeyEvent.KEYCODE_FORWARD) MappedAction.SWITCH_HOST_2 else MappedAction.NONE
            },
            executeHostSwitch = {
                switchCalls++
                SwitchExecutionFeedback(true, false, "2번 전환", "OK")
            },
            executeCycleHost = { SwitchExecutionFeedback(false, false, "N/A", "N/A") },
            executeSystemAction = { true }
        )

        // Exact Tab S9 Ultra Book Cover events: ALT_LEFT(57) and CTRL_LEFT(113) unmapped -> pass through
        val altRes = router.handleKeyEvent(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.ACTION_DOWN, 0, "KEYCODE_ALT_LEFT", "Book Cover Keyboard (EF-DX925)", "DOWN · scan=56")
        val ctrlRes = router.handleKeyEvent(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.ACTION_DOWN, 0, "KEYCODE_CTRL_LEFT", "Book Cover Keyboard (EF-DX925)", "DOWN · scan=29")
        assertFalse(altRes.consumed)
        assertNull(altRes.actionExecuted)
        assertFalse(ctrlRes.consumed)
        assertNull(ctrlRes.actionExecuted)
        assertEquals(0, switchCalls)

        // Mapped button -> consumed & dispatched
        val fwdRes = router.handleKeyEvent(KeyEvent.KEYCODE_FORWARD, KeyEvent.ACTION_DOWN, 0, "KEYCODE_FORWARD", "MX Master 4", "DOWN")
        assertTrue(fwdRes.consumed)
        assertEquals(MappedAction.SWITCH_HOST_2, fwdRes.actionExecuted)
        assertEquals(1, switchCalls)
    }
}
