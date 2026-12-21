package kr.logiswitch.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
import kr.logiswitch.transport.HidppLiveButtonManager
import kr.logiswitch.transport.KeyboardReconnectHelper
import kr.logiswitch.transport.SwitchCoordinator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure, testable matcher & deduplicated trigger engine for "한무무 키보드 따라가기".
 *
 * - Matches by MAC address OR normalized external keyboard name (supporting dual-MAC BT5.0Keyboard).
 * - Strictly ignores built-in / POGO cover devices (e.g., Book Cover Keyboard, sec_touchpad_pogo).
 * - Enforces [wasKeyboardInputActive] state guard so GATT reconnect probe failures (ACL_DISCONNECTED
 *   when the keyboard was NOT actively connected as an OS HID input device) NEVER falsely switch the mouse.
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
    private val wasKeyboardInputActive = AtomicBoolean(false)
    private val cooldownMs = 3000L

    fun isKeyboardInputActive(): Boolean = wasKeyboardInputActive.get()

    /**
     * Marks the watched keyboard as genuinely active as an OS input device.
     * Only real HID input sources (InputDeviceAdded, HID_HOST_CONNECTED, InitialInputScan) should activate this;
     * raw ACL_CONNECTED alone is ignored so a GATT reconnect probe cannot arm a false disconnect trigger.
     */
    fun onKeyboardInputActive(
        source: String,
        eventAddress: String?,
        eventName: String?
    ): Boolean {
        if (source !in REAL_INPUT_ACTIVE_SOURCES) return false
        val cfg = readConfig()
        if (!matchesWatchedKeyboardIdentity(cfg, eventAddress, eventName)) return false
        wasKeyboardInputActive.set(true)
        return true
    }

    fun markKeyboardInputInactive() {
        wasKeyboardInputActive.set(false)
    }

    fun matchesWatchedKeyboardIdentity(
        config: FollowConfig,
        eventAddress: String?,
        eventName: String?
    ): Boolean {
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

    fun matchesWatchedKeyboard(
        config: FollowConfig,
        eventAddress: String?,
        eventName: String?
    ): Boolean {
        if (!config.enabled) return false
        return matchesWatchedKeyboardIdentity(config, eventAddress, eventName)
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
        if (!wasKeyboardInputActive.get()) {
            DiagnosticLogBus.log("FOLLOW", "[$source] 스킵(실제 키보드 입력 연결 상태가 아니었음 — 재연결 프로브 무시)")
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
        wasKeyboardInputActive.set(false)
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
        private val REAL_INPUT_ACTIVE_SOURCES = setOf(
            "InputDeviceAdded",
            "HID_HOST_CONNECTED",
            "InitialInputScan"
        )

        private fun normalizeName(raw: String?): String =
            raw?.lowercase()?.replace(Regex("[^a-z0-9가-힣]"), "").orEmpty()
    }
}

/**
 * Listens for external Bluetooth keyboard (e.g., 한무무 / BT5.0Keyboard) ACL, HID Host,
 * and Bluetooth adapter state events.
 */
class BluetoothFollowReceiver : BroadcastReceiver() {

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return

        if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            when (state) {
                BluetoothAdapter.STATE_ON -> {
                    KeyboardReconnectHelper.onBluetoothTurnedOn(
                        context = context.applicationContext,
                        isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
                    )
                }
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    KeyboardReconnectHelper.onBluetoothTurnedOff()
                }
            }
            return
        }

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
                HidppLiveButtonManager.onLogitechDeviceReturned(
                    context.applicationContext, device.address, devName
                )
                KeyboardReconnectHelper.onLogitechMouseReturned(
                    context = context.applicationContext,
                    mouseName = devName,
                    isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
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
                    HidppLiveButtonManager.onLogitechDeviceReturned(
                        context.applicationContext, device.address, devName
                    )
                    KeyboardReconnectHelper.onLogitechMouseReturned(
                        context = context.applicationContext,
                        mouseName = devName,
                        isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
                    )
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

    @Volatile
    private var persistentCoordinator: FollowTriggerCoordinator? = null

    private fun getCoordinator(context: Context): FollowTriggerCoordinator {
        val existing = persistentCoordinator
        if (existing != null) return existing
        synchronized(this) {
            persistentCoordinator?.let { return it }
            val appCtx = context.applicationContext
            val created = FollowTriggerCoordinator(
                readConfig = { readCurrentConfig(appCtx) },
                executeSwitch = { resolvedTargetHostIndex, _ ->
                    val sc = SwitchCoordinator(appCtx)
                    val outcome = sc.switchToHostDetailed(resolvedTargetHostIndex, useGroup = false)
                    outcome.feedback.succeeded to outcome.feedback.title
                }
            )
            persistentCoordinator = created
            return created
        }
    }

    private fun readCurrentConfig(appCtx: Context): FollowTriggerCoordinator.FollowConfig {
        val prefs = AppPreferences(appCtx)
        val liveCur = HidppLiveButtonManager.currentHostIndex.value
            ?: prefs.confirmedHostIndex
            ?: prefs.localDeviceChannelIndex
        val liveCount = HidppLiveButtonManager.hostCount.value.coerceIn(2, 3)
        return FollowTriggerCoordinator.FollowConfig(
            enabled = prefs.followKeyboardEnabled,
            watchedAddress = prefs.followKeyboardAddress,
            watchedName = prefs.followKeyboardName,
            targetHostIndex = prefs.followTargetHostIndex,
            debounceMs = prefs.followDebounceMs,
            currentHostIndex = liveCur,
            hostCount = liveCount
        )
    }

    fun isWatchedKeyboardInputActive(): Boolean =
        persistentCoordinator?.isKeyboardInputActive() == true

    /**
     * Synchronizes [wasKeyboardInputActive] from live InputManager keyboard names
     * (e.g., on AccessibilityService connect or Activity device refresh).
     */
    fun syncInitialConnectedKeyboards(context: Context, connectedKeyboardNames: Collection<String>) {
        val engine = getCoordinator(context)
        val cfg = readCurrentConfig(context.applicationContext)
        val matched = connectedKeyboardNames.firstOrNull { name ->
            engine.matchesWatchedKeyboardIdentity(cfg, null, name)
        }
        if (matched != null) {
            engine.onKeyboardInputActive("InitialInputScan", null, matched)
        } else if (pendingJob?.isActive != true) {
            engine.markKeyboardInputInactive()
        }
    }

    fun onKeyboardDisconnected(
        context: Context,
        source: String,
        eventAddress: String?,
        eventName: String?
    ) {
        val appCtx = context.applicationContext
        val engine = getCoordinator(appCtx)
        val cfg = readCurrentConfig(appCtx)
        val label = eventName?.takeIf { it.isNotBlank() } ?: AppPreferences(appCtx).followKeyboardName

        // If a pending switch is already queued for this departure, deduplicate cleanly
        if (pendingJob?.isActive == true && engine.matchesWatchedKeyboardIdentity(cfg, eventAddress, eventName)) {
            val targetLabel = if (cfg.targetHostIndex == AppPreferences.FOLLOW_TARGET_CYCLE) "순환" else "${(cfg.targetHostIndex ?: 0) + 1}번"
            DiagnosticLogBus.log("FOLLOW", "[$source] '$label' 이탈 추가 확인 (이미 ${targetLabel} 전환 예약 중)")
            return
        }

        val wasActiveBefore = engine.isKeyboardInputActive()
        val isWatched = engine.matchesWatchedKeyboardIdentity(cfg, eventAddress, eventName)
        val decision = engine.evaluateDisconnect(source, eventAddress, eventName)

        if (wasActiveBefore && isWatched) {
            engine.markKeyboardInputInactive()
            // Schedule 3.5s grace period -> passive autoConnect=true standby
            KeyboardReconnectHelper.onKeyboardDeparted(appCtx, eventAddress, label)
        }

        if (decision == null) return
        val (targetHost, debounceMs) = decision
        val targetLabel = if (targetHost == AppPreferences.FOLLOW_TARGET_CYCLE) "순환" else "${targetHost + 1}번"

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
        val appCtx = context.applicationContext
        val engine = getCoordinator(appCtx)
        val cfg = readCurrentConfig(appCtx)
        if (!engine.matchesWatchedKeyboardIdentity(cfg, eventAddress, eventName)) return
        val label = eventName ?: AppPreferences(appCtx).followKeyboardName

        val activatedRealHid = engine.onKeyboardInputActive(source, eventAddress, eventName)
        if (activatedRealHid) {
            KeyboardReconnectHelper.onKeyboardHidConfirmed(appCtx, label)
            if (cancelPending()) {
                val msg = "[$source] '$label' 재연결됨 → 예약된 자동 호스트 전환 취소"
                DiagnosticLogBus.log("FOLLOW", msg)
                DiagnosticLogBus.setLastFollowStatus(msg)
            } else {
                DiagnosticLogBus.log("FOLLOW", "[$source] 감시 키보드 '$label' HID 입력 연결 감지")
            }
        } else {
            // ACL_CONNECTED alone: do NOT arm wasKeyboardInputActive so GATT probe failures cannot trigger follow switch
            DiagnosticLogBus.log("FOLLOW", "[$source] 감시 키보드 '$label' BLE ACL 연결 감지 (HID 입력 대기)")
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
            val engine = getCoordinator(context)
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
