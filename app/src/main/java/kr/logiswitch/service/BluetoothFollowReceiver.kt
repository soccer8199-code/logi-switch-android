package kr.logiswitch.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.transport.DeviceDiscoveryManager
import kr.logiswitch.transport.SwitchCoordinator

/**
 * Listens for external Bluetooth keyboard (e.g., 한무무 / Hansung BT keyboard) ACL disconnect events.
 * When the watched keyboard disconnects (e.g., switched back to PC), waits for the configured
 * debounce period (cancelling if it reconnects), and automatically switches Logitech mouse/group
 * to the configured target host channel.
 */
class BluetoothFollowReceiver : BroadcastReceiver() {

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        if (device == null) return

        // Always keep real-time ACL state cache fresh for the UI
        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> DeviceDiscoveryManager.onAclConnectionChanged(device.address, true)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> DeviceDiscoveryManager.onAclConnectionChanged(device.address, false)
        }

        val prefs = AppPreferences(context)
        if (!prefs.followKeyboardEnabled) return

        val watchedAddr = prefs.followKeyboardAddress ?: return
        if (!device.address.equals(watchedAddr, ignoreCase = true)) return

        val devName = try {
            device.name ?: watchedAddr
        } catch (_: SecurityException) {
            watchedAddr
        }

        when (action) {
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val targetHost = prefs.followTargetHostIndex
                if (targetHost == null) {
                    DiagnosticLogBus.log(
                        "FOLLOW",
                        "감시 키보드($devName) 연결 해제 감지 — 이동할 대상 채널이 지정되지 않아 건너뜀"
                    )
                    return
                }
                val debounceMs = prefs.followDebounceMs
                DiagnosticLogBus.log(
                    "FOLLOW",
                    "감시 키보드($devName) 연결 해제 감지 → ${debounceMs}ms 디바운스 후 호스트 ${targetHost + 1}번 자동 전환 시도"
                )
                FollowKeyboardController.scheduleSwitch(
                    context = context.applicationContext,
                    debounceMs = debounceMs,
                    targetHostIndex = targetHost,
                    keyboardName = devName
                )
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (FollowKeyboardController.cancelPending()) {
                    DiagnosticLogBus.log(
                        "FOLLOW",
                        "감시 키보드($devName) 재연결됨 → 예약된 자동 호스트 전환 취소"
                    )
                }
            }
        }
    }
}

object FollowKeyboardController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var pendingJob: Job? = null

    fun scheduleSwitch(
        context: Context,
        debounceMs: Long,
        targetHostIndex: Int,
        keyboardName: String
    ) {
        pendingJob?.cancel()
        pendingJob = scope.launch {
            delay(debounceMs)
            DiagnosticLogBus.log(
                "FOLLOW",
                "디바운스 완료: '$keyboardName' 따라가기 → 호스트 ${targetHostIndex + 1}번 전환 실행"
            )
            val coordinator = SwitchCoordinator(context)
            coordinator.switchToHost(targetHostIndex)
            pendingJob = null
        }
    }

    fun cancelPending(): Boolean {
        val job = pendingJob ?: return false
        val wasActive = job.isActive
        job.cancel()
        pendingJob = null
        return wasActive
    }
}
