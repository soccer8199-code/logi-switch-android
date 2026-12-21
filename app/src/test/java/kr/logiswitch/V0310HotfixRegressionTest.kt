package kr.logiswitch

import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.service.FollowTriggerCoordinator
import kr.logiswitch.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V0310HotfixRegressionTest {

    @Test
    fun bareAclConnectAndDisconnectNeverTriggerFollowSwitch() {
        DiagnosticLogBus.resetInMemoryForTest()
        var switchCalls = 0
        val coord = FollowTriggerCoordinator(
            readConfig = {
                FollowTriggerCoordinator.FollowConfig(
                    enabled = true,
                    watchedAddress = "AA:BB:CC:DD:EE:01",
                    watchedName = "BT5.0Keyboard",
                    targetHostIndex = AppPreferences.FOLLOW_TARGET_CYCLE,
                    debounceMs = 1500L,
                    currentHostIndex = 1,
                    hostCount = 3
                )
            },
            executeSwitch = { _, _ ->
                switchCalls++
                true to "전환 완료"
            },
            clockMs = { 50_000L }
        )

        // Repeated bare ACL_CONNECTED / GATT_CONNECTED events must NEVER arm wasKeyboardInputActive
        assertFalse(coord.onKeyboardInputActive("ACL_CONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertFalse(coord.onKeyboardInputActive("GATT_CONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertFalse(coord.isKeyboardInputActive())

        // Subsequent ACL_DISCONNECTED must be ignored completely (zero mouse switches!)
        assertNull(coord.evaluateDisconnect("ACL_DISCONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertEquals(0, switchCalls)
        assertTrue(
            DiagnosticLogBus.fullLogText().contains("실제 키보드 입력 연결 상태가 아니었음")
        )
    }

    @Test
    fun realHidInputConnectionArmsFollowAndNormalDepartureTriggersOnceThenResets() {
        DiagnosticLogBus.resetInMemoryForTest()
        var switchCalls = 0
        var lastTarget = -1
        val coord = FollowTriggerCoordinator(
            readConfig = {
                FollowTriggerCoordinator.FollowConfig(
                    enabled = true,
                    watchedAddress = "AA:BB:CC:DD:EE:01",
                    watchedName = "BT5.0Keyboard",
                    targetHostIndex = AppPreferences.FOLLOW_TARGET_CYCLE,
                    debounceMs = 1500L,
                    currentHostIndex = 1,
                    hostCount = 3
                )
            },
            executeSwitch = { target, _ ->
                switchCalls++
                lastTarget = target
                true to "전환 완료"
            },
            clockMs = { 60_000L }
        )

        // Genuine OS HID connection via HID_HOST_CONNECTED arms wasKeyboardInputActive
        assertTrue(coord.onKeyboardInputActive("HID_HOST_CONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertTrue(coord.isKeyboardInputActive())

        // Normal keyboard departure triggers follow switch
        val decision = coord.evaluateDisconnect("InputDeviceRemoved", null, "BT5.0Keyboard")
        assertNotNull(decision)
        val (ok, _) = coord.executeNow("InputDeviceRemoved", "BT5.0Keyboard", decision!!.first)
        assertTrue(ok)
        assertEquals(1, switchCalls)
        assertEquals(2, lastTarget) // Channel 2 (idx 1) -> cycles to Channel 3 (idx 2)
        assertFalse("Must reset wasKeyboardInputActive after departure", coord.isKeyboardInputActive())

        // Any later bare ACL_DISCONNECTED after reset must NOT trigger again
        assertNull(coord.evaluateDisconnect("ACL_DISCONNECTED", "AA:BB:CC:DD:EE:01", "BT5.0Keyboard"))
        assertEquals(1, switchCalls)
    }

    @Test
    fun v0310ReleaseNotesHeaderParsesVersionCodeAndSha256ForInAppUpdater() {
        val sampleSha = "a".repeat(64)
        val releaseJson = """
            {
              "tag_name": "v0.3.10",
              "html_url": "https://github.com/soccer8199-code/logi-switch-android/releases/tag/v0.3.10",
              "body": "## LogiSwitch v0.3.10\n\nversionCode: 13\nSHA256: $sampleSha\n\n### Hotfix",
              "assets": [
                {
                  "name": "LogiSwitch-v0.3.10-signed.apk",
                  "browser_download_url": "https://github.com/soccer8199-code/logi-switch-android/releases/download/v0.3.10/LogiSwitch-v0.3.10-signed.apk",
                  "size": 13900000
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseReleaseJson(releaseJson).getOrThrow()
        assertEquals("v0.3.10", parsed.tagName)
        assertEquals(13, parsed.versionCode)
        assertEquals(sampleSha, parsed.expectedSha256)
        assertTrue(AppUpdater.isUpdateAvailable(currentVersionCode = 12, latestVersionCode = parsed.versionCode))
    }
}
