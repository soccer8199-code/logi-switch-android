package kr.logiswitch

import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.service.FollowTriggerCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowKeyboardTriggerTest {

    @Test
    fun matchesDualMacSameNameBt50KeyboardAndStrictlyIgnoresSamsungBookCover() {
        var config = FollowTriggerCoordinator.FollowConfig(
            enabled = true,
            watchedAddress = "AA:BB:CC:DD:EE:01",
            watchedName = "BT5.0Keyboard",
            targetHostIndex = 0, // Channel 1 (PC)
            debounceMs = 1500L
        )
        var switchExecutions = 0
        var lastTarget = -1
        var nowMs = 10_000L

        val coord = FollowTriggerCoordinator(
            readConfig = { config },
            executeSwitch = { target, _ ->
                switchExecutions++
                lastTarget = target
                true to "전환 완료"
            },
            clockMs = { nowMs }
        )

        // Keyboard is genuinely connected as an OS input device first
        assertTrue(coord.onKeyboardInputActive("InputDeviceAdded", null, "BT5.0Keyboard"))

        // 1. InputDeviceRemoved (no MAC, only cached name "BT5.0Keyboard") -> matches!
        val inputDecision = coord.evaluateDisconnect("InputDeviceRemoved", null, "BT5.0Keyboard")
        assertNotNull(inputDecision)
        assertEquals(0, inputDecision!!.first)

        // 2. ACL_DISCONNECTED from a DIFFERENT MAC of the same dual-slot BT5.0Keyboard -> matches!
        val altMacDecision = coord.evaluateDisconnect("ACL_DISCONNECTED", "AA:BB:CC:DD:EE:02", "BT5.0Keyboard")
        assertNotNull(altMacDecision)
        assertEquals(0, altMacDecision!!.first)

        // 3. Samsung Book Cover Keyboard & POGO touchpad -> strictly ignored!
        assertFalse(coord.matchesWatchedKeyboard(config, null, "Book Cover Keyboard (EF-DX925)"))
        assertFalse(coord.matchesWatchedKeyboard(config, null, "sec_touchpad_pogo"))
        assertNull(coord.evaluateDisconnect("InputDeviceRemoved", null, "Book Cover Keyboard (EF-DX925)"))

        // 4. Simultaneous InputDeviceRemoved + ACL_DISCONNECTED + HID_HOST_DISCONNECTED -> executes ONLY ONCE (cooldown)
        val (ok1, _) = coord.executeNow("InputDeviceRemoved", "BT5.0Keyboard", 0)
        assertTrue(ok1)
        assertEquals(1, switchExecutions)
        assertEquals(0, lastTarget)

        // 200ms later, ACL_DISCONNECTED & HID_HOST_DISCONNECTED arrive -> suppressed by 3s cooldown!
        nowMs += 200L
        assertNull(coord.evaluateDisconnect("ACL_DISCONNECTED", "AA:BB:CC:DD:EE:02", "BT5.0Keyboard"))
        assertNull(coord.evaluateDisconnect("HID_HOST_DISCONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        val (ok2, _) = coord.executeNow("ACL_DISCONNECTED", "BT5.0Keyboard", 0)
        assertFalse(ok2)
        assertEquals(1, switchExecutions)
    }

    @Test
    fun configChangesTakeEffectImmediatelyWithoutRestartIncludingCycleMode() {
        DiagnosticLogBus.resetInMemoryForTest()
        var config = FollowTriggerCoordinator.FollowConfig(
            enabled = false,
            watchedAddress = null,
            watchedName = "선택된 키보드 없음",
            targetHostIndex = null,
            debounceMs = 1000L
        )
        var cycled = false
        var nowMs = 50_000L

        val coord = FollowTriggerCoordinator(
            readConfig = { config },
            executeSwitch = { _, isCycle ->
                cycled = isCycle
                true to "순환 전환 완료"
            },
            clockMs = { nowMs }
        )

        // Disabled initially -> skipped
        assertNull(coord.evaluateDisconnect("InputDeviceRemoved", null, "BT5.0Keyboard"))

        // User turns ON + picks BT5.0Keyboard + selects CYCLE in UI -> takes effect IMMEDIATELY!
        config = config.copy(
            enabled = true,
            watchedName = "BT5.0Keyboard",
            targetHostIndex = AppPreferences.FOLLOW_TARGET_CYCLE
        )
        assertTrue(coord.onKeyboardInputActive("InputDeviceAdded", null, "BT5.0Keyboard"))
        val decision = coord.evaluateDisconnect("InputDeviceRemoved", null, "BT5.0Keyboard")
        assertNotNull(decision)
        assertEquals(AppPreferences.FOLLOW_TARGET_CYCLE, decision!!.first)

        val (ok, _) = coord.executeNow("InputDeviceRemoved", "BT5.0Keyboard", decision.first)
        assertTrue(ok)
        assertTrue(cycled)
    }
}
