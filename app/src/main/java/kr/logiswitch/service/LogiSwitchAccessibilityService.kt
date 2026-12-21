package kr.logiswitch.service

import android.accessibilityservice.AccessibilityService
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kr.logiswitch.BuildConfig
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.transport.SwitchCoordinator

/**
 * AccessibilityService that intercepts external mouse side buttons and non-text shortcuts,
 * routes them through [KeyRemapRouter] (without logging printable text keystrokes),
 * and executes user-configured host switches or Android system actions safely.
 */
class LogiSwitchAccessibilityService : AccessibilityService() {

    private lateinit var prefs: AppPreferences
    private lateinit var coordinator: SwitchCoordinator
    private lateinit var router: KeyRemapRouter
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val dynamicAclReceiver = BluetoothFollowReceiver()
    private var aclReceiverRegistered = false

    // InputManager listener for fast, reliable BLE keyboard disconnect detection (e.g., BT5.0Keyboard)
    private var inputManager: InputManager? = null
    private val cachedExternalKeyboards = ConcurrentHashMap<Int, String>()
    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            val im = inputManager
            val dev = im?.let { runCatching { it.getInputDevice(deviceId) }.getOrNull() }
            if (dev != null && !dev.isVirtual && kr.logiswitch.transport.DeviceDiscoveryManager.isLogitechDeviceName(dev.name)) {
                kr.logiswitch.transport.KeyboardReconnectHelper.onLogitechMouseReturned(
                    context = this@LogiSwitchAccessibilityService,
                    mouseName = dev.name,
                    isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
                )
            }
            val name = cacheIfExternalKeyboard(deviceId) ?: return
            FollowKeyboardController.onKeyboardConnected(
                context = this@LogiSwitchAccessibilityService,
                source = "InputDeviceAdded",
                eventAddress = null,
                eventName = name
            )
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            val removedName = cachedExternalKeyboards.remove(deviceId) ?: return
            FollowKeyboardController.onKeyboardDisconnected(
                context = this@LogiSwitchAccessibilityService,
                source = "InputDeviceRemoved",
                eventAddress = null,
                eventName = removedName
            )
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            cacheIfExternalKeyboard(deviceId)
        }
    }

    private fun cacheIfExternalKeyboard(deviceId: Int): String? {
        val im = inputManager ?: return null
        val dev = runCatching { im.getInputDevice(deviceId) }.getOrNull() ?: return null
        if (dev.isVirtual) return null
        val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) dev.isExternal else (dev.vendorId != 0 || dev.productId != 0)
        if (!isExternal) return null
        val isKeyboard = dev.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
            dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        if (!isKeyboard) return null
        val name = dev.name?.trim().orEmpty()
        if (name.isEmpty() || kr.logiswitch.transport.DeviceDiscoveryManager.isCoverOrTouchpadName(name)) {
            return null
        }
        cachedExternalKeyboards[deviceId] = name
        return name
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        DiagnosticLogBus.init(this)
        DiagnosticLogBus.installCrashHandler(this, "v${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})")

        prefs = AppPreferences(this)
        coordinator = SwitchCoordinator(this)
        router = KeyRemapRouter(
            isRemapEnabled = { ::prefs.isInitialized && prefs.remapEnabled },
            getActionForKeyCode = { code -> prefs.getButtonAction(code) },
            executeHostSwitch = { hostIdx ->
                val lastHidpp = kr.logiswitch.transport.HidppLiveButtonManager.lastHidppTriggerMs.get()
                if (System.currentTimeMillis() - lastHidpp < 450L) {
                    DiagnosticLogBus.log("REMAP-RESULT", "HID++ 직접 감지에서 이미 처리됨(중복 실행 방지)")
                    return@KeyRemapRouter SwitchExecutionFeedback(
                        succeeded = false,
                        title = "HID++ 직접 감지로 이미 처리됨",
                        detail = "중복 전환을 방지했습니다."
                    )
                }
                serviceScope.launch {
                    runCatching {
                        val outcome = coordinator.switchToHostDetailed(hostIdx, prefs.remapUsesGroupSwitch)
                        val verdict = if (outcome.feedback.succeeded) "성공" else "실패(${outcome.feedback.failureStage ?: "원인 미확인"})"
                        DiagnosticLogBus.log("REMAP-RESULT", "호스트 ${hostIdx + 1}번 전환 응답: $verdict · ${outcome.feedback.detail}")
                    }.onFailure { t ->
                        DiagnosticLogBus.log("REMAP-RESULT", "호스트 ${hostIdx + 1}번 전환 예외(${t.javaClass.simpleName}): ${t.message}")
                    }
                }
                SwitchExecutionFeedback(
                    succeeded = false, // Async execution; actual verdict is logged by REMAP-RESULT (never fake success!)
                    title = "호스트 ${hostIdx + 1}번 전환 요청 전송됨 (응답 대기 중)",
                    detail = "실제 전환 결과는 진단 로그(REMAP-RESULT)에 기록됩니다."
                )
            },
            executeCycleHost = {
                val current = prefs.confirmedHostIndex ?: prefs.localDeviceChannelIndex ?: 0
                val next = (current + 1) % 3
                serviceScope.launch {
                    runCatching {
                        val outcome = coordinator.switchToHostDetailed(next, prefs.remapUsesGroupSwitch)
                        val verdict = if (outcome.feedback.succeeded) "성공" else "실패(${outcome.feedback.failureStage ?: "원인 미확인"})"
                        DiagnosticLogBus.log("REMAP-RESULT", "순환 전환(${next + 1}번) 응답: $verdict · ${outcome.feedback.detail}")
                    }.onFailure { t ->
                        DiagnosticLogBus.log("REMAP-RESULT", "순환 전환 예외(${t.javaClass.simpleName}): ${t.message}")
                    }
                }
                SwitchExecutionFeedback(
                    succeeded = false,
                    title = "순환 전환(${next + 1}번) 요청 전송됨 (응답 대기 중)",
                    detail = "실제 전환 결과는 진단 로그(REMAP-RESULT)에 기록됩니다."
                )
            },
            executeSystemAction = { action -> executeGlobalAction(action) }
        )

        if (!aclReceiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    dynamicAclReceiver,
                    IntentFilter().apply {
                        addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                        addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                        addAction(BluetoothFollowReceiver.ACTION_HID_HOST_CONNECTION_STATE_CHANGED)
                        addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                    },
                    ContextCompat.RECEIVER_EXPORTED
                )
                aclReceiverRegistered = true
            }
        }

        runCatching {
            val im = getSystemService(Context.INPUT_SERVICE) as? InputManager
            inputManager = im
            if (im != null) {
                im.inputDeviceIds.forEach { id -> cacheIfExternalKeyboard(id) }
                FollowKeyboardController.syncInitialConnectedKeyboards(
                    this,
                    cachedExternalKeyboards.values
                )
                kr.logiswitch.transport.KeyboardReconnectHelper.syncFromPreferences(
                    this,
                    isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
                )
                im.registerInputDeviceListener(inputDeviceListener, Handler(Looper.getMainLooper()))
                DiagnosticLogBus.log(
                    "FOLLOW",
                    "3중 키보드 이탈 감시 등록 완료 (InputDevice=${cachedExternalKeyboards.values.distinct().joinToString().ifEmpty { "없음" }}, 대상=${prefs.followKeyboardName}, 목표=${prefs.followTargetHostIndex?.let { if (it == AppPreferences.FOLLOW_TARGET_CYCLE) "순환" else "${it + 1}번" } ?: "미지정"}, 재연결보조=${prefs.keyboardAutoReconnectEnabled})"
                )
            }
        }
        DiagnosticLogBus.setAccessibilityActive(true)
        kr.logiswitch.transport.HidppLiveButtonManager.systemActionHandler = { act -> executeGlobalAction(act) }
        // Auto-start live 0x1B04 BLE listener in background when AccessibilityService connects
        serviceScope.launch {
            runCatching {
                val snap = coordinator.refreshSnapshot()
                val logiEntry = snap.connectedPeripherals
                    .firstOrNull { it.isLogitech && !it.bleAddress.isNullOrBlank() }
                if (logiEntry != null) {
                    kr.logiswitch.transport.HidppLiveButtonManager.syncIfNeeded(
                        this@LogiSwitchAccessibilityService,
                        logiEntry.bleAddress,
                        deviceName = logiEntry.displayName
                    )
                }
            }
        }
        DiagnosticLogBus.log("A11Y", "LogiSwitch 접근성 서비스 연결됨 (버튼 리매핑 활성)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Key-filtering service; window events are not needed.
    }

    override fun onInterrupt() {
        DiagnosticLogBus.log("A11Y", "접근성 서비스 일시 중단됨")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (aclReceiverRegistered) {
            runCatching { unregisterReceiver(dynamicAclReceiver) }
            aclReceiverRegistered = false
        }
        runCatching { inputManager?.unregisterInputDeviceListener(inputDeviceListener) }
        cachedExternalKeyboards.clear()
        DiagnosticLogBus.setAccessibilityActive(false)
        kr.logiswitch.transport.HidppLiveButtonManager.systemActionHandler = null
        serviceScope.cancel()
        DiagnosticLogBus.log("A11Y", "접근성 서비스 종료됨")
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        return try {
            if (!::router.isInitialized) return super.onKeyEvent(event)
            val keyCode = event.keyCode
            val keyName = KeyEvent.keyCodeToString(keyCode)
            val actionStr = when (event.action) {
                KeyEvent.ACTION_DOWN -> "DOWN"
                KeyEvent.ACTION_UP -> "UP"
                else -> "ACT(${event.action})"
            }
            val dev: InputDevice? = event.device
            val devName = dev?.name ?: "ExternalInput"
            val vidPid = if (dev != null) {
                "VID=0x%04X PID=0x%04X".format(dev.vendorId, dev.productId)
            } else {
                ""
            }
            val detail = "$actionStr · scan=${event.scanCode} · src=0x${event.source.toString(16)} $vidPid".trim()
            val result = router.handleKeyEvent(
                keyCode = keyCode,
                action = event.action,
                repeatCount = event.repeatCount,
                keyName = keyName,
                deviceName = devName,
                detail = detail
            )
            if (result.consumed) true else super.onKeyEvent(event)
        } catch (t: Throwable) {
            DiagnosticLogBus.log("A11Y", "onKeyEvent 예외(${t.javaClass.simpleName}): ${t.message}")
            super.onKeyEvent(event)
        }
    }

    private fun executeGlobalAction(action: MappedAction): Boolean = when (action) {
        MappedAction.SYSTEM_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
        MappedAction.SYSTEM_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
        MappedAction.SYSTEM_RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        MappedAction.SYSTEM_SPLIT_SCREEN -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                @Suppress("DEPRECATION")
                performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            } else {
                false
            }
        }
        MappedAction.SYSTEM_NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        else -> false
    }
}
