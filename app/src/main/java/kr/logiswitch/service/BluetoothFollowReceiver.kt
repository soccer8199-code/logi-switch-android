package kr.logiswitch.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure, testable matcher & deduplicated trigger engine for "한무무 키보드 따라가기".
 *
 * - Matches by MAC address OR normalized external keyboard name (supporting dual-MAC BT5.0Keyboard).
 * - Strictly ignores built-in / POGO cover devices (e.g., Book Cover Keyboard, sec_touchpad_pogo).
 * - Deduplicates simultaneous InputDeviceRemoved + ACL_DISCONNECTED + HID_HOST_DISCONNECTED triggers
 *   via a single debounced timer + post-switch cooldown.
 */
class FollowTriggerCoordinator(
    private val readConfig: () -> FollowConfig,
    private val executeSwitch: (targetHostIndex: Int, isCycle: Boolean) -> Pair<Boolean, String>,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    data class FollowConfig(
        val enabled: Boolean,
        val watchedAddress: String?,
        val watchedName: String?,
        val targetHostIndex: Int?, // 0..2 or AppPreferences.FOLLOW_TARGET_CYCLE (3)
        val debounceMs: Long,
        val currentHostIndex: Int? = null,
        val hostCount: Int = 3
    )

    private val lastExecutedMs = AtomicLong(0L)
    private val cooldownMs = 3000L

    fun matchesWatchedKeyboard(
        config: FollowConfig,
        eventAddress: String?,
        eventName: String?
    ): Boolean {
        if (!config.enabled) return false
        if (!eventName.isNullOrBlank() && DeviceDiscoveryManager.isCoverOrTouchpadName(eventName)) {
            return false
        }
        val watchedAddr = config.watchedAddress?.trim()
        if (!watchedAddr.isNullOrEmpty() && !eventAddress.isNullOrBlank() &&
            watchedAddr.equals(eventAddress.trim(), ignoreCase = true)
        ) {
            return true
        }
        val watchedNorm = normalizeName(config.watchedName)
        val eventNorm = normalizeName(eventName)
        if (watchedNorm.isNotEmpty() && eventNorm.isNotEmpty() &&
            watchedNorm != normalizeName("선택된 키보드 없음") &&
            watchedNorm == eventNorm
        ) {
            return true
        }
        return false
    }

    /**
     * Evaluates a disconnect event. Returns the targetHostIndex to schedule, or null if skipped.
     */
    fun evaluateDisconnect(
        source: String,
        eventAddress: String?,
        eventName: String?
    ): Pair<Int, Long>? {
        val cfg = readConfig()
        val label = eventName?.takeIf { it.isNotBlank() } ?: "BT키보드"
        if (!cfg.enabled) {
            return null
        }
        if (!matchesWatchedKeyboard(cfg, eventAddress, eventName)) {
            if (!eventName.isNullOrBlank() && !DeviceDiscoveryManager.isCoverOrTouchpadName(eventName)) {
                DiagnosticLogBus.log("FOLLOW", "[$source] 스킵(대상 불일치): $label != ${cfg.watchedName}")
            }
            return null
        }
        val target = cfg.targetHostIndex
        if (target == null) {
            val msg = "[$source] '$label' 이탈 감지 — 이동할 대상 채널이 미지정이라 건너뜀"
            DiagnosticLogBus.log("FOLLOW", msg)
            DiagnosticLogBus.setLastFollowStatus(msg)
            return null
        }
        val now = clockMs()
        if (now - lastExecutedMs.get() < cooldownMs) {
            DiagnosticLogBus.log("FOLLOW", "[$source] '$label' 중복 트리거 무시(쿨다운 중)")
            return null
        }
        return target to cfg.debounceMs
    }

    fun executeNow(source: String, keyboardLabel: String, targetHostIndex: Int): Pair<Boolean, String> {
        val now = clockMs()
        if (now - lastExecutedMs.get() < cooldownMs) {
            DiagnosticLogBus.log("FOLLOW", "[$source] '$keyboardLabel' 쿨다운 중 중복 실행 방지")
            return false to "중복 실행 방지"
        }
        lastExecutedMs.set(now)
        val cfg = readConfig()
        val isCycle = targetHostIndex == AppPreferences.FOLLOW_TARGET_CYCLE

        // Guardrail: prevent pointless same-channel switch (destination == current confirmed host)
        if (!isCycle && cfg.currentHostIndex != null && targetHostIndex == cfg.currentHostIndex) {
            val warn = "[$source] 목적지(${targetHostIndex + 1}번)가 현재 이 기기 채널(${cfg.currentHostIndex + 1}번)과 같아 제자리 전환을 건너뜁니다 — 다른 채널 또는 순환을 선택하세요"
            DiagnosticLogBus.log("FOLLOW", warn)
            DiagnosticLogBus.setLastFollowStatus(warn)
            return false to "현재 기기와 같은 채널(${targetHostIndex + 1}번)이라 건너뜀"
        }

        val resolvedTarget = if (isCycle) {
            val cur = cfg.currentHostIndex ?: 0
            val count = cfg.hostCount.coerceIn(2, 3)
            val next = (cur + 1) % count
            DiagnosticLogBus.log("FOLLOW", "[$source] 순환 계산: 현재=${cur + 1}번 → 순환 목표=${next + 1}번 (총 ${count}채널)")
            next
        } else {
            targetHostIndex
        }

        val targetText = if (isCycle) {
            "순환(${resolvedTarget + 1}번)"
        } else {
            "${resolvedTarget + 1}번 채널"
        }
        DiagnosticLogBus.log("FOLLOW", "[$source] 디바운스 완료: '$keyboardLabel' 따라가기 → $targetText 전환 실행")

        val (ok, detail) = try {
            executeSwitch(resolvedTarget, isCycle)
        } catch (t: Throwable) {
            false to "예외(${t.javaClass.simpleName}): ${t.message}"
        }

        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now))
        val status = "[$ts] '$keyboardLabel'($source) → $targetText: ${if (ok) "성공" else "실패"} ($detail)"
        DiagnosticLogBus.log("FOLLOW", status)
        DiagnosticLogBus.setLastFollowStatus(status)
        return ok to detail
    }

    companion object {
        private fun normalizeName(raw: String?): String =
            raw?.lowercase()?.replace(Regex("[^a-z0-9가-힣]"), "").orEmpty()
    }
}

/**
 * Listens for external Bluetooth keyboard (e.g., 한무무 / BT5.0Keyboard) ACL & HID Host disconnect events.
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

        val devName = try {
            device.name?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: SecurityException) {
            null
        }

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                DeviceDiscoveryManager.onAclConnectionChanged(device.address, true)
                kr.logiswitch.transport.HidppLiveButtonManager.onLogitechDeviceReturned(
                    context.applicationContext, device.address, devName
                )
                FollowKeyboardController.onKeyboardConnected(
                    context = context.applicationContext,
                    source = "ACL_CONNECTED",
                    eventAddress = device.address,
                    eventName = devName
                )
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                DeviceDiscoveryManager.onAclConnectionChanged(device.address, false)
                FollowKeyboardController.onKeyboardDisconnected(
                    context = context.applicationContext,
                    source = "ACL_DISCONNECTED",
                    eventAddress = device.address,
                    eventName = devName
                )
            }
            ACTION_HID_HOST_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    DeviceDiscoveryManager.onAclConnectionChanged(device.address, false)
                    FollowKeyboardController.onKeyboardDisconnected(
                        context = context.applicationContext,
                        source = "HID_HOST_DISCONNECTED",
                        eventAddress = device.address,
                        eventName = devName
                    )
                } else if (state == BluetoothProfile.STATE_CONNECTED) {
                    DeviceDiscoveryManager.onAclConnectionChanged(device.address, true)
                    FollowKeyboardController.onKeyboardConnected(
                        context = context.applicationContext,
                        source = "HID_HOST_CONNECTED",
                        eventAddress = device.address,
                        eventName = devName
                    )
                }
            }
        }
    }

    companion object {
        const val ACTION_HID_HOST_CONNECTION_STATE_CHANGED =
            "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED"
    }
}

object FollowKeyboardController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var pendingJob: Job? = null

    private fun buildCoordinator(context: Context): FollowTriggerCoordinator {
        val appCtx = context.applicationContext
        return FollowTriggerCoordinator(
            readConfig = {
                val prefs = AppPreferences(appCtx)
                val liveCur = kr.logiswitch.transport.HidppLiveButtonManager.currentHostIndex.value
                    ?: prefs.confirmedHostIndex
                    ?: prefs.localDeviceChannelIndex
                val liveCount = kr.logiswitch.transport.HidppLiveButtonManager.hostCount.value.coerceIn(2, 3)
                FollowTriggerCoordinator.FollowConfig(
                    enabled = prefs.followKeyboardEnabled,
                    watchedAddress = prefs.followKeyboardAddress,
                    watchedName = prefs.followKeyboardName,
                    targetHostIndex = prefs.followTargetHostIndex,
                    debounceMs = prefs.followDebounceMs,
                    currentHostIndex = liveCur,
                    hostCount = liveCount
                )
            },
            executeSwitch = { resolvedTargetHostIndex, _ ->
                val sc = SwitchCoordinator(appCtx)
                val outcome = sc.switchToHostDetailed(resolvedTargetHostIndex, useGroup = false)
                outcome.feedback.succeeded to outcome.feedback.title
            }
        )
    }

    fun onKeyboardDisconnected(
        context: Context,
        source: String,
        eventAddress: String?,
        eventName: String?
    ) {
        val engine = buildCoordinator(context)
        val decision = engine.evaluateDisconnect(source, eventAddress, eventName) ?: return
        val (targetHost, debounceMs) = decision
        val label = eventName?.takeIf { it.isNotBlank() } ?: AppPreferences(context).followKeyboardName
        val targetLabel = if (targetHost == AppPreferences.FOLLOW_TARGET_CYCLE) "순환" else "${targetHost + 1}번"

        // If a pending switch is already queued, keep it without resetting infinitely across multiple sources
        if (pendingJob?.isActive == true) {
            DiagnosticLogBus.log("FOLLOW", "[$source] '$label' 이탈 추가 확인 (이미 ${targetLabel} 전환 예약 중)")
            return
        }

        DiagnosticLogBus.log("FOLLOW", "[$source] '$label' 이탈 감지 → ${debounceMs}ms 디바운스 후 $targetLabel 자동 전환 예약")
        pendingJob = scope.launch {
            delay(debounceMs)
            engine.executeNow(source, label, targetHost)
            pendingJob = null
        }
    }

    fun onKeyboardConnected(
        context: Context,
        source: String,
        eventAddress: String?,
        eventName: String?
    ) {
        val prefs = AppPreferences(context)
        val cfg = FollowTriggerCoordinator.FollowConfig(
            enabled = prefs.followKeyboardEnabled,
            watchedAddress = prefs.followKeyboardAddress,
            watchedName = prefs.followKeyboardName,
            targetHostIndex = prefs.followTargetHostIndex,
            debounceMs = prefs.followDebounceMs
        )
        val engine = buildCoordinator(context)
        if (!engine.matchesWatchedKeyboard(cfg, eventAddress, eventName)) return
        val label = eventName ?: prefs.followKeyboardName
        if (cancelPending()) {
            val msg = "[$source] '$label' 재연결됨 → 예약된 자동 호스트 전환 취소"
            DiagnosticLogBus.log("FOLLOW", msg)
            DiagnosticLogBus.setLastFollowStatus(msg)
        } else {
            DiagnosticLogBus.log("FOLLOW", "[$source] 감시 키보드 '$label' 연결 감지")
        }
    }

    fun testFollowSwitchNow(context: Context, onComplete: (Boolean, String) -> Unit) {
        val prefs = AppPreferences(context)
        val target = prefs.followTargetHostIndex
        if (target == null) {
            onComplete(false, "먼저 이동할 대상 채널(1·2·3 또는 순환)을 선택해 주세요.")
            return
        }
        scope.launch {
            val engine = buildCoordinator(context)
            val (ok, detail) = engine.executeNow("수동 테스트", prefs.followKeyboardName, target)
            onComplete(ok, detail)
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
