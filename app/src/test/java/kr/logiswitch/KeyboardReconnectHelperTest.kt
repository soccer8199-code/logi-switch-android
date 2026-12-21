package kr.logiswitch

import kotlinx.coroutines.Dispatchers
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.service.FollowTriggerCoordinator
import kr.logiswitch.transport.KeyboardReconnectEngine
import kr.logiswitch.transport.KeyboardReconnectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class KeyboardReconnectHelperTest {

    private data class ConnectCall(
        val address: String,
        val autoConnect: Boolean,
        val callback: KeyboardReconnectEngine.GattEventCallback,
        val handle: FakeGattHandle
    )

    private class FakeGattHandle(
        private val openCount: AtomicInteger,
        private val maxConcurrent: AtomicInteger
    ) : KeyboardReconnectEngine.GattHandle {
        @Volatile
        var closed: Boolean = false
        val closeCalls = AtomicInteger(0)

        init {
            val cur = openCount.incrementAndGet()
            maxConcurrent.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
        }

        override fun close() {
            closeCalls.incrementAndGet()
            if (!closed) {
                closed = true
                openCount.decrementAndGet()
            }
        }
    }

    private class FakeGattConnector : KeyboardReconnectEngine.GattConnector {
        val calls = CopyOnWriteArrayList<ConnectCall>()
        val openCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        override fun connect(
            address: String,
            autoConnect: Boolean,
            callback: KeyboardReconnectEngine.GattEventCallback
        ): KeyboardReconnectEngine.GattHandle {
            val handle = FakeGattHandle(openCount, maxConcurrent)
            calls += ConnectCall(address, autoConnect, callback, handle)
            return handle
        }
    }

    @Test
    fun filtersTargetStrictlyToExternalNonLogitechNonCoverKeyboard() {
        assertTrue(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertTrue(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:02", "Hansung GK898B"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:01", "MX Master 4"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:01", "MX Keys Mini"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:01", "Book Cover Keyboard (EF-DX925)"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:01", "sec_touchpad_pogo"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget(null, "BT5.0Keyboard"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget("", "BT5.0Keyboard"))
        assertFalse(KeyboardReconnectEngine.isEligibleKeyboardTarget("AA:BB:CC:DD:EE:01", "선택된 키보드 없음"))
    }

    @Test
    fun waitsGracePeriodAfterDepartureBeforeRegisteringAutoConnectTrue() {
        assertEquals(3_500L, KeyboardReconnectEngine.DEFAULT_GRACE_PERIOD_MS)
        assertEquals(4_000L, KeyboardReconnectEngine.DEFAULT_ACTIVE_TIMEOUT_MS)
        assertEquals(4_000L, KeyboardReconnectEngine.DEFAULT_HID_VERIFY_TIMEOUT_MS)

        val connector = FakeGattConnector()
        val logs = CopyOnWriteArrayList<String>()
        val engine = KeyboardReconnectEngine(
            connector = connector,
            dispatcher = Dispatchers.IO,
            gracePeriodMs = 150L,
            activeTimeoutMs = 200L,
            hidVerifyTimeoutMs = 200L,
            postHidCloseDelayMs = 40L,
            logger = { logs += it }
        )

        engine.onKeyboardDeparted(enabled = true, address = "AA:BB:CC:DD:EE:01", name = "BT5.0Keyboard")

        // Immediately after departure (before grace period), NO connectGatt call may be issued!
        Thread.sleep(40L)
        assertEquals(KeyboardReconnectState.GRACE_WAIT, engine.status.value.state)
        assertEquals("Must not reconnect during grace period", 0, connector.calls.size)

        // After grace period elapses, passive autoConnect=true MUST be registered
        Thread.sleep(200L)
        assertEquals(1, connector.calls.size)
        assertTrue("Expected passive autoConnect=true", connector.calls[0].autoConnect)
        assertEquals(KeyboardReconnectState.PASSIVE_WAITING, engine.status.value.state)
        assertEquals(1, connector.maxConcurrent.get())

        engine.stop()
        assertEquals(0, connector.openCount.get())
    }

    @Test
    fun mouseReturnTriggersActiveConnectAndFallsBackToAutoConnectOnTimeoutOrError() {
        val connector = FakeGattConnector()
        val logs = CopyOnWriteArrayList<String>()
        val engine = KeyboardReconnectEngine(
            connector = connector,
            dispatcher = Dispatchers.IO,
            gracePeriodMs = 80L,
            activeTimeoutMs = 150L,
            hidVerifyTimeoutMs = 150L,
            postHidCloseDelayMs = 40L,
            logger = { logs += it }
        )

        // 1. Start in passive autoConnect=true waiting mode
        engine.syncState(enabled = true, address = "AA:BB:CC:DD:EE:01", name = "BT5.0Keyboard", isHidConnectedNow = false)
        assertEquals(1, connector.calls.size)
        assertTrue(connector.calls[0].autoConnect)

        // 2. MX Master 4 returns -> closes passive handle and tries active autoConnect=false
        engine.onLogitechMouseReturned(enabled = true, address = "AA:BB:CC:DD:EE:01", name = "BT5.0Keyboard", isHidConnectedNow = false)
        assertTrue("Previous passive handle must be closed before active connect", connector.calls[0].handle.closed)
        assertEquals(2, connector.calls.size)
        assertFalse("Mouse return must use active autoConnect=false", connector.calls[1].autoConnect)
        assertEquals(KeyboardReconnectState.ACTIVE_CONNECTING, engine.status.value.state)
        assertEquals("Never more than 1 concurrent BluetoothGatt handle", 1, connector.maxConcurrent.get())

        // 3. Active connect times out -> closes active handle and falls back to passive autoConnect=true
        Thread.sleep(230L)
        assertTrue("Timed-out active handle must be closed", connector.calls[1].handle.closed)
        assertEquals(3, connector.calls.size)
        assertTrue("Must fall back to passive autoConnect=true after timeout", connector.calls[2].autoConnect)
        assertEquals(KeyboardReconnectState.PASSIVE_WAITING, engine.status.value.state)

        // 4. Manual 1-tap active attempt fails with status=133 -> closes handle and falls back to passive autoConnect=true
        val (started, _) = engine.triggerManualReconnectNow("AA:BB:CC:DD:EE:01", "BT5.0Keyboard", isHidConnectedNow = false)
        assertTrue(started)
        assertEquals(4, connector.calls.size)
        assertFalse(connector.calls[3].autoConnect)
        connector.calls[3].callback.onDisconnected(133)

        assertTrue("Failed status=133 handle must be closed", connector.calls[3].handle.closed)
        assertEquals(5, connector.calls.size)
        assertTrue("Must fall back to autoConnect=true after status=133", connector.calls[4].autoConnect)
        assertEquals("Never more than 1 concurrent handle across entire lifecycle", 1, connector.maxConcurrent.get())

        engine.stop()
        assertEquals(0, connector.openCount.get())
    }

    @Test
    fun distinguishesRealHidBindSuccessFromAclOnlyOneUiLimitAndClosesHandleSafely() {
        val connector = FakeGattConnector()
        val logs = CopyOnWriteArrayList<String>()
        val engine = KeyboardReconnectEngine(
            connector = connector,
            dispatcher = Dispatchers.IO,
            gracePeriodMs = 80L,
            activeTimeoutMs = 200L,
            hidVerifyTimeoutMs = 150L,
            postHidCloseDelayMs = 40L,
            logger = { logs += it }
        )

        // Case A: BLE ACL connects AND OS HID binds -> success + close() after 40ms
        engine.triggerManualReconnectNow("AA:BB:CC:DD:EE:01", "BT5.0Keyboard", isHidConnectedNow = false)
        connector.calls[0].callback.onConnected()
        assertEquals(KeyboardReconnectState.VERIFYING_HID, engine.status.value.state)

        engine.onKeyboardHidConfirmed("BT5.0Keyboard")
        assertEquals(KeyboardReconnectState.CONNECTED, engine.status.value.state)
        assertTrue(logs.any { it.contains("HID 입력 활성화 확인! (자동 재연결 성공)") })

        Thread.sleep(90L)
        assertTrue("Auxiliary GATT handle must be closed after HID confirmation", connector.calls[0].handle.closed)
        assertEquals(0, connector.openCount.get())

        // Case B: BLE ACL connects, but OS HID NEVER binds within timeout -> honest ACL_ONLY_NO_HID + close()
        engine.triggerManualReconnectNow("AA:BB:CC:DD:EE:01", "BT5.0Keyboard", isHidConnectedNow = false)
        connector.calls[1].callback.onConnected()
        assertEquals(KeyboardReconnectState.VERIFYING_HID, engine.status.value.state)

        Thread.sleep(220L)
        assertEquals(KeyboardReconnectState.ACL_ONLY_NO_HID, engine.status.value.state)
        assertTrue(
            "Must honestly report OS HID non-binding instead of fake success",
            logs.any { it.contains("OS HID 입력 프로필 미결합") }
        )
        assertTrue("ACL-only timed-out handle must be closed", connector.calls[1].handle.closed)
        assertEquals(0, connector.openCount.get())
    }

    @Test
    fun followCoordinatorIgnoresAclDisconnectFromReconnectProbeButTriggersAfterRealHidInput() {
        DiagnosticLogBus.resetInMemoryForTest()
        var switchCalls = 0
        val coord = FollowTriggerCoordinator(
            readConfig = {
                FollowTriggerCoordinator.FollowConfig(
                    enabled = true,
                    watchedAddress = "AA:BB:CC:DD:EE:01",
                    watchedName = "BT5.0Keyboard",
                    targetHostIndex = 0, // Channel 1 (PC)
                    debounceMs = 1500L,
                    currentHostIndex = 1, // Tablet is on Channel 2
                    hostCount = 3
                )
            },
            executeSwitch = { _, _ ->
                switchCalls++
                true to "전환 완료"
            },
            clockMs = { 50_000L }
        )

        // 1. Keyboard is NOT connected as HID input. Reconnect probe triggers ACL_CONNECTED then ACL_DISCONNECTED.
        assertFalse("Raw ACL_CONNECTED alone must NOT arm wasKeyboardInputActive", coord.onKeyboardInputActive("ACL_CONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertFalse(coord.isKeyboardInputActive())

        val probeDisconnect = coord.evaluateDisconnect("ACL_DISCONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard")
        assertNull("Reconnect probe ACL_DISCONNECTED must NEVER switch the mouse", probeDisconnect)
        assertEquals(0, switchCalls)
        assertTrue(
            DiagnosticLogBus.fullLogText().contains("실제 키보드 입력 연결 상태가 아니었음 — 재연결 프로브 무시")
        )

        // 2. Now OS genuinely attaches the keyboard as an HID InputDevice (InputDeviceAdded)
        assertTrue(coord.onKeyboardInputActive("InputDeviceAdded", null, "BT5.0Keyboard"))
        assertTrue(coord.isKeyboardInputActive())

        // 3. User switches keyboard away -> InputDeviceRemoved MUST trigger follow switch!
        val realDisconnect = coord.evaluateDisconnect("InputDeviceRemoved", null, "BT5.0Keyboard")
        assertNotNull(realDisconnect)
        assertEquals(0, realDisconnect!!.first)

        val (ok, _) = coord.executeNow("InputDeviceRemoved", "BT5.0Keyboard", realDisconnect.first)
        assertTrue(ok)
        assertEquals(1, switchCalls)
        assertFalse("After execution, wasKeyboardInputActive resets to false", coord.isKeyboardInputActive())
    }
}
