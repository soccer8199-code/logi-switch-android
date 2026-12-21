package kr.logiswitch.service

import android.view.KeyEvent
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.data.SwitchExecutionFeedback
import java.util.concurrent.ConcurrentHashMap

data class RemapDispatchResult(
    val consumed: Boolean,
    val actionExecuted: MappedAction? = null,
    val feedback: SwitchExecutionFeedback? = null
)

/**
 * Pure, testable key-event router for LogiSwitchAccessibilityService.
 *
 * Privacy guarantee: never logs or records printable text keystrokes (A-Z, 0-9, space, punctuation).
 * Honesty guarantee: logs and propagates the actual SwitchExecutionFeedback (never fakes success).
 */
class KeyRemapRouter(
    private val isRemapEnabled: () -> Boolean,
    private val getActionForKeyCode: (Int) -> MappedAction,
    private val executeHostSwitch: (hostIndex: Int) -> SwitchExecutionFeedback,
    private val executeCycleHost: () -> SwitchExecutionFeedback,
    private val executeSystemAction: (MappedAction) -> Boolean
) {
    private val consumedKeyCodes = ConcurrentHashMap.newKeySet<Int>()

    fun handleKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        keyName: String,
        deviceName: String,
        detail: String
    ): RemapDispatchResult {
        // Privacy: never record printable text keys into diagnostic monitor
        if (!isPrintableTextKey(keyCode)) {
            DiagnosticLogBus.recordInput(
                kind = "KEY",
                codeLabel = "$keyName ($keyCode)",
                detail = detail,
                deviceName = deviceName
            )
        }

        // One-shot button capture mode from Buttons tab
        val captureCallback = DiagnosticLogBus.onNextKeyCaptured
        if (captureCallback != null && action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
            if (!isPrintableTextKey(keyCode)) {
                DiagnosticLogBus.onNextKeyCaptured = null
                captureCallback(keyCode, keyName)
                consumedKeyCodes.add(keyCode)
                DiagnosticLogBus.log("A11Y", "커스텀 버튼 캡처됨: $keyName ($keyCode)")
                return RemapDispatchResult(consumed = true)
            }
        }

        if (!isRemapEnabled()) {
            return RemapDispatchResult(consumed = false)
        }

        if (action == KeyEvent.ACTION_UP) {
            val wasConsumed = consumedKeyCodes.remove(keyCode)
            return RemapDispatchResult(consumed = wasConsumed)
        }

        if (action != KeyEvent.ACTION_DOWN || repeatCount > 0) {
            return RemapDispatchResult(consumed = false)
        }

        val mapped = getActionForKeyCode(keyCode)
        if (mapped == MappedAction.NONE) {
            return RemapDispatchResult(consumed = false)
        }

        consumedKeyCodes.add(keyCode)
        DiagnosticLogBus.log("REMAP", "이벤트 수신($keyName) → 매핑 해석(${mapped.labelKo})")

        val feedback = when (mapped) {
            MappedAction.NONE -> null
            MappedAction.SWITCH_HOST_1 -> runSwitchSafely(keyName, 0) { executeHostSwitch(0) }
            MappedAction.SWITCH_HOST_2 -> runSwitchSafely(keyName, 1) { executeHostSwitch(1) }
            MappedAction.SWITCH_HOST_3 -> runSwitchSafely(keyName, 2) { executeHostSwitch(2) }
            MappedAction.CYCLE_NEXT_HOST -> runSwitchSafely(keyName, -1) { executeCycleHost() }
            MappedAction.SYSTEM_BACK,
            MappedAction.SYSTEM_HOME,
            MappedAction.SYSTEM_RECENTS,
            MappedAction.SYSTEM_SPLIT_SCREEN,
            MappedAction.SYSTEM_NOTIFICATIONS -> {
                val ok = runCatching { executeSystemAction(mapped) }.getOrDefault(false)
                DiagnosticLogBus.log("REMAP", "시스템 동작(${mapped.labelKo}) 실행 결과: ${if (ok) "성공" else "실패"}")
                SwitchExecutionFeedback(
                    succeeded = ok,
                    title = if (ok) "${mapped.labelKo} 실행됨" else "${mapped.labelKo} 실행 실패",
                    detail = if (ok) "안드로이드 전역 동작을 실행했습니다." else "접근성 서비스가 전역 동작을 수행하지 못했습니다."
                )
            }
        }

        return RemapDispatchResult(consumed = true, actionExecuted = mapped, feedback = feedback)
    }

    private fun runSwitchSafely(
        keyName: String,
        targetHostIndex: Int,
        block: () -> SwitchExecutionFeedback
    ): SwitchExecutionFeedback {
        return try {
            val fb = block()
            val status = if (fb.succeeded) "성공" else "실패(${fb.failureStage ?: "원인 미확인"})"
            DiagnosticLogBus.log(
                "REMAP",
                "키 매핑 전환 결과 [$keyName → ${if (targetHostIndex >= 0) "${targetHostIndex + 1}번" else "순환"}]: $status · ${fb.detail}"
            )
            fb
        } catch (t: Throwable) {
            val fb = SwitchExecutionFeedback(
                succeeded = false,
                title = "키 매핑 전환 중 예외 발생",
                detail = "${t.javaClass.simpleName}: ${t.message ?: "알 수 없는 오류"}",
                failureStage = "키 매핑 전환 실행",
                nextAction = "진단 결과를 복사해 확인해 주세요."
            )
            DiagnosticLogBus.log("REMAP", "키 매핑 전환 예외: ${fb.detail}")
            fb
        }
    }

    companion object {
        /**
         * Returns true for normal typing / text input keys so personal text is never recorded.
         */
        fun isPrintableTextKey(keyCode: Int): Boolean {
            if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) return true
            if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) return true
            if (keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) return true
            return keyCode in setOf(
                KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_DEL,
                KeyEvent.KEYCODE_FORWARD_DEL,
                KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_COMMA,
                KeyEvent.KEYCODE_PERIOD,
                KeyEvent.KEYCODE_MINUS,
                KeyEvent.KEYCODE_EQUALS,
                KeyEvent.KEYCODE_LEFT_BRACKET,
                KeyEvent.KEYCODE_RIGHT_BRACKET,
                KeyEvent.KEYCODE_BACKSLASH,
                KeyEvent.KEYCODE_SEMICOLON,
                KeyEvent.KEYCODE_APOSTROPHE,
                KeyEvent.KEYCODE_SLASH,
                KeyEvent.KEYCODE_GRAVE,
                KeyEvent.KEYCODE_AT,
                KeyEvent.KEYCODE_PLUS,
                KeyEvent.KEYCODE_STAR,
                KeyEvent.KEYCODE_POUND,
                KeyEvent.KEYCODE_SHIFT_LEFT,
                KeyEvent.KEYCODE_SHIFT_RIGHT,
                KeyEvent.KEYCODE_CAPS_LOCK,
                KeyEvent.KEYCODE_LANGUAGE_SWITCH
            )
        }
    }
}
