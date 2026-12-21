package kr.logiswitch

import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.HidppControlCapability
import kr.logiswitch.data.MappedAction
import kr.logiswitch.engine.ReprogControlInfo
import kr.logiswitch.service.FollowTriggerCoordinator
import kr.logiswitch.transport.HidppButtonEventProcessor
import kr.logiswitch.transport.HidppLiveButtonManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V038FixesRegressionTest {

    @Test
    fun blocksNonLogitechDevicesFromLiveHidppGattConnect() {
        assertTrue(HidppLiveButtonManager.shouldAllowLiveGattConnect("MX Master 4"))
        assertTrue(HidppLiveButtonManager.shouldAllowLiveGattConnect("MX Keys Mini"))
        assertFalse("BT5.0Keyboard must never open HID++ GATT", HidppLiveButtonManager.shouldAllowLiveGattConnect("BT5.0Keyboard"))
        assertFalse("Unnamed LE Audio device must never open HID++ GATT", HidppLiveButtonManager.shouldAllowLiveGattConnect(null))
        assertFalse("Empty name must never open HID++ GATT", HidppLiveButtonManager.shouldAllowLiveGattConnect(""))
        assertFalse("Galaxy Buds / audio must never open HID++ GATT", HidppLiveButtonManager.shouldAllowLiveGattConnect("Galaxy Buds3 Pro"))
        assertFalse("Book Cover Keyboard must never open HID++ GATT", HidppLiveButtonManager.shouldAllowLiveGattConnect("Book Cover Keyboard (EF-DX925)"))
    }

    @Test
    fun suppressesImmediateReconnectAfterPeerUserDisconnectUntilExplicitReturn() {
        val baseTime = 100_000L
        HidppLiveButtonManager.markIntentionalHostSwitchAway(baseTime)

        // Routine refresh 100ms after status=19 (PEER_USER) MUST be suppressed (no pointless 7s timeout)
        assertTrue(HidppLiveButtonManager.isReconnectSuppressed(baseTime + 100L, explicitReturnEvent = false))

        // Explicit return event (ACL_CONNECTED / InputDeviceAdded for MX Master 4) bypasses suppression
        assertFalse(HidppLiveButtonManager.isReconnectSuppressed(baseTime + 500L, explicitReturnEvent = true))

        // Clearing suppression allows normal reconnect
        HidppLiveButtonManager.clearReconnectSuppression()
        assertFalse(HidppLiveButtonManager.isReconnectSuppressed(baseTime + 100L, explicitReturnEvent = false))
    }

    @Test
    fun verifiedLiveStateUpdatesCapabilityAndCycleCalculatesFromRealCurrentHost() {
        DiagnosticLogBus.resetInMemoryForTest()
        HidppLiveButtonManager.updateVerifiedStateForTest(
            capability = HidppControlCapability.BLE_VENDOR_HIDPP,
            protocolVersion = "v4.5",
            hostIdx = 1, // Currently on Channel 2 (0-based 1)
            totalHosts = 3
        )
        assertEquals(HidppControlCapability.BLE_VENDOR_HIDPP, HidppLiveButtonManager.verifiedCapability.value)
        assertEquals("v4.5", HidppLiveButtonManager.verifiedProtocolVersion.value)
        assertEquals(1, HidppLiveButtonManager.currentHostIndex.value)

        var resolvedTarget = -1
        val coord = FollowTriggerCoordinator(
            readConfig = {
                FollowTriggerCoordinator.FollowConfig(
                    enabled = true,
                    watchedAddress = "AA:BB:CC:DD:EE:01",
                    watchedName = "BT5.0Keyboard",
                    targetHostIndex = AppPreferences.FOLLOW_TARGET_CYCLE,
                    debounceMs = 1500L,
                    currentHostIndex = HidppLiveButtonManager.currentHostIndex.value,
                    hostCount = HidppLiveButtonManager.hostCount.value
                )
            },
            executeSwitch = { target, _ ->
                resolvedTarget = target
                true to "전환 완료"
            },
            clockMs = { 50_000L }
        )

        val (ok, _) = coord.executeNow("InputDeviceRemoved", "BT5.0Keyboard", AppPreferences.FOLLOW_TARGET_CYCLE)
        assertTrue(ok)
        assertEquals("Channel 2 (idx 1) must cycle to Channel 3 (idx 2)", 2, resolvedTarget)
    }

    @Test
    fun sameChannelGuardSkipsPointlessSwitchAndSkipsRedundantDivertWrites() {
        DiagnosticLogBus.resetInMemoryForTest()
        var switchCalled = false
        val coord = FollowTriggerCoordinator(
            readConfig = {
                FollowTriggerCoordinator.FollowConfig(
                    enabled = true,
                    watchedAddress = null,
                    watchedName = "BT5.0Keyboard",
                    targetHostIndex = 1, // Destination = Channel 2
                    debounceMs = 1500L,
                    currentHostIndex = 1, // Current device is ALSO Channel 2!
                    hostCount = 3
                )
            },
            executeSwitch = { _, _ ->
                switchCalled = true
                true to "OK"
            },
            clockMs = { 70_000L }
        )

        val (ok, msg) = coord.executeNow("InputDeviceRemoved", "BT5.0Keyboard", 1)
        assertFalse(ok)
        assertFalse("Same-channel switch must be skipped", switchCalled)
        assertTrue(msg.contains("같은 채널"))

        // Redundant divert writes: calling applyMappedDiverts 3 times with unchanged CID 0x01A0 sends ONLY 1 BLE write!
        val controls = listOf(ReprogControlInfo(0x01A0, 0x0109, 0x31, 0, 1, 1, 0))
        var divertWriteCount = 0
        val proc = HidppButtonEventProcessor(
            getMappedAction = { cid -> if (cid == 0x01A0) MappedAction.CYCLE_NEXT_HOST else MappedAction.NONE },
            setDivert = { _, _ ->
                divertWriteCount++
                Result.success(Unit)
            },
            onSwitchHost = {},
            onCycleHost = {}
        )
        proc.applyMappedDiverts(controls)
        proc.applyMappedDiverts(controls)
        proc.applyMappedDiverts(controls)
        assertEquals("Already-active CID must not be re-written redundantly", 1, divertWriteCount)

        // With forceReapply=true (e.g., 0x1D4B reconnect), it re-applies cleanly
        proc.applyMappedDiverts(controls, forceReapply = true)
        assertEquals(2, divertWriteCount)
    }
}
