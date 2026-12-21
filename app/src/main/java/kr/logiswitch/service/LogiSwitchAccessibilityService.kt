package kr.logiswitch.service

import android.accessibilityservice.AccessibilityService
import android.bluetooth.BluetoothDevice
import android.content.IntentFilter
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.MappedAction
import kr.logiswitch.transport.SwitchCoordinator
import java.util.concurrent.ConcurrentHashMap

/**
 * AccessibilityService that intercepts external mouse side buttons and keyboard shortcuts,
 * publishes live KeyEvents to DiagnosticLogBus, and executes user-configured host switches
 * or Android system actions.
 */
class LogiSwitchAccessibilityService : AccessibilityService() {

    private lateinit var prefs: AppPreferences
    private lateinit var coordinator: SwitchCoordinator
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Tracks keyCodes whose ACTION_DOWN was consumed so we also consume their ACTION_UP
    private val consumedKeyCodes = ConcurrentHashMap.newKeySet<Int>()
    private val dynamicAclReceiver = BluetoothFollowReceiver()
    private var aclReceiverRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = AppPreferences(this)
        coordinator = SwitchCoordinator(this)
        if (!aclReceiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    dynamicAclReceiver,
                    IntentFilter().apply {
                        addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                        addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                    },
                    ContextCompat.RECEIVER_EXPORTED
                )
                aclReceiverRegistered = true
            }
        }
        DiagnosticLogBus.setAccessibilityActive(true)
        DiagnosticLogBus.log("A11Y", "LogiSwitch 접근성 서비스 연결됨 (버튼 리매핑 & 키 모니터 활성)")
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
        DiagnosticLogBus.setAccessibilityActive(false)
        serviceScope.cancel()
        DiagnosticLogBus.log("A11Y", "접근성 서비스 종료됨")
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val keyName = KeyEvent.keyCodeToString(keyCode)
        val actionStr = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"
            KeyEvent.ACTION_UP -> "UP"
            else -> "ACT(${event.action})"
        }
        val dev: InputDevice? = event.device
        val devName = dev?.name ?: "UnknownDevice(id=${event.deviceId})"
        val vidPid = if (dev != null) {
            "VID=0x%04X PID=0x%04X".format(dev.vendorId, dev.productId)
        } else {
            ""
        }

        // Always publish to live input monitor
        DiagnosticLogBus.recordInput(
            kind = "KEY",
            codeLabel = "$keyName ($keyCode)",
            detail = "$actionStr · scan=${event.scanCode} · src=0x${event.source.toString(16)} $vidPid".trim(),
            deviceName = devName
        )

        // Key-capture mode from Button Mapping tab
        val captureCallback = DiagnosticLogBus.onNextKeyCaptured
        if (captureCallback != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            DiagnosticLogBus.onNextKeyCaptured = null
            captureCallback(keyCode, keyName)
            consumedKeyCodes.add(keyCode)
            DiagnosticLogBus.log("A11Y", "커스텀 버튼 캡처됨: $keyName ($keyCode) from $devName")
            return true
        }

        if (!::prefs.isInitialized || !prefs.remapEnabled) {
            return super.onKeyEvent(event)
        }

        // Consume matching ACTION_UP for keys we handled on ACTION_DOWN
        if (event.action == KeyEvent.ACTION_UP) {
            return if (consumedKeyCodes.remove(keyCode)) true else super.onKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) {
            return super.onKeyEvent(event)
        }

        val mapped = prefs.getButtonAction(keyCode)
        if (mapped == MappedAction.NONE) {
            return super.onKeyEvent(event)
        }

        consumedKeyCodes.add(keyCode)
        executeMappedAction(keyName, mapped)
        return true
    }

    private fun executeMappedAction(keyName: String, action: MappedAction) {
        DiagnosticLogBus.log("REMAP", "$keyName → ${action.labelKo}")
        val useGroup = prefs.remapUsesGroupSwitch

        when (action) {
            MappedAction.NONE -> Unit
            MappedAction.SWITCH_HOST_1 -> serviceScope.launch { coordinator.switchToHost(0, useGroup) }
            MappedAction.SWITCH_HOST_2 -> serviceScope.launch { coordinator.switchToHost(1, useGroup) }
            MappedAction.SWITCH_HOST_3 -> serviceScope.launch { coordinator.switchToHost(2, useGroup) }
            MappedAction.CYCLE_NEXT_HOST -> serviceScope.launch { coordinator.cycleNextHost(useGroup) }
            MappedAction.SYSTEM_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            MappedAction.SYSTEM_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            MappedAction.SYSTEM_RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            MappedAction.SYSTEM_SPLIT_SCREEN -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    @Suppress("DEPRECATION")
                    performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                }
            }
            MappedAction.SYSTEM_NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        }
    }
}
