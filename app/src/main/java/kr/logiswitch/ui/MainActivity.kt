package kr.logiswitch.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kr.logiswitch.BuildConfig
import kr.logiswitch.data.AppPreferences
import kr.logiswitch.data.DefaultRemappableButtons
import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DiagnosticLogBus
import kr.logiswitch.data.HidppControlCapability
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.MappedAction
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.service.FollowKeyboardController
import kr.logiswitch.service.LogiSwitchAccessibilityService
import kr.logiswitch.transport.BleHidppTransport
import kr.logiswitch.transport.DeviceDiscoveryManager
import kr.logiswitch.transport.HidppLiveButtonManager
import kr.logiswitch.transport.KeyboardReconnectHelper
import kr.logiswitch.transport.SwitchCoordinator
import kr.logiswitch.transport.UsbHidppTransport
import kr.logiswitch.ui.screens.ButtonsScreen
import kr.logiswitch.ui.screens.DevicesScreen
import kr.logiswitch.ui.screens.SettingsScreen
import kr.logiswitch.ui.screens.UpdateUiState
import kr.logiswitch.ui.theme.LogiColors
import kr.logiswitch.ui.theme.LogiSwitchTheme
import kr.logiswitch.updater.AppUpdater
import kr.logiswitch.updater.ReleaseInfo
import java.io.File

class MainActivity : ComponentActivity(), InputManager.InputDeviceListener {

    private lateinit var prefs: AppPreferences
    private lateinit var coordinator: SwitchCoordinator
    private lateinit var inputManager: InputManager
    private val mainHandler = Handler(Looper.getMainLooper())

    // Compose UI State
    private var selectedTab by mutableIntStateOf(0)
    private var snapshot by mutableStateOf(DeviceDiscoverySnapshot())
    private var channelNames by mutableStateOf(AppPreferences.DEFAULT_CHANNEL_NAMES)
    private var confirmedHostIndex by mutableStateOf<Int?>(null)
    private var localDeviceChannelIndex by mutableStateOf<Int?>(null)
    private var switchingHostIndex by mutableStateOf<Int?>(null)
    private var lastSwitchFeedback by mutableStateOf<SwitchExecutionFeedback?>(null)
    private var hidppCapability by mutableStateOf(HidppControlCapability.UNKNOWN)
    private var hasBtPermission by mutableStateOf(true)
    private var isAccessibilityEnabled by mutableStateOf(false)

    private var followKeyboardEnabled by mutableStateOf(false)
    private var followKeyboardName by mutableStateOf("선택된 키보드 없음")
    private var followTargetHostIndex by mutableStateOf<Int?>(null)
    private var keyboardAutoReconnectEnabled by mutableStateOf(false)
    private var groupSwitchMode by mutableStateOf(false)

    private var remapEnabled by mutableStateOf(true)
    private var isCapturingKey by mutableStateOf(false)
    private var buttonActions by mutableStateOf<Map<Int, MappedAction>>(emptyMap())
    private var cidActions by mutableStateOf<Map<Int, MappedAction>>(emptyMap())
    private var customKeyCodes by mutableStateOf<Set<Int>>(emptySet())
    private var knownCids by mutableStateOf<Set<Int>>(emptySet())

    private var updateState by mutableStateOf(UpdateUiState())
    private var pendingInstallApk: File? = null

    private var showChannelEditorDialog by mutableStateOf(false)
    private var showFollowKeyboardDialog by mutableStateOf(false)
    private var showBleDiagDialog by mutableStateOf(false)
    private var bleDiagRunning by mutableStateOf(false)

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.all { it }
        DiagnosticLogBus.log("PERM", "블루투스 권한 결과: ${if (granted) "허용됨" else "일부 거부됨"}")
        hasBtPermission = checkBtPermissionsGranted()
        refreshDevicesAsync()
    }

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApk
        if (apk != null && apk.exists() && AppUpdater.canInstallPackages(this)) {
            pendingInstallApk = null
            launchApkInstaller(apk)
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbHidppTransport.ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            val name = dev?.let { UsbHidppTransport.describeReceiver(it) } ?: "USB 수신기"
            DiagnosticLogBus.log("USB", "$name 권한 결과: ${if (granted) "허용됨" else "거부됨"}")
            if (granted) refreshDevicesAsync()
        }
    }

    private val btAclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (state) {
                    BluetoothAdapter.STATE_ON -> {
                        KeyboardReconnectHelper.onBluetoothTurnedOn(
                            this@MainActivity,
                            isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
                        )
                        refreshDevicesAsync()
                    }
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        KeyboardReconnectHelper.onBluetoothTurnedOff()
                        refreshDevicesAsync()
                    }
                }
                return
            }
            val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            if (dev != null) {
                val devName = try {
                    dev.name?.trim()
                } catch (_: SecurityException) {
                    null
                }
                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        DeviceDiscoveryManager.onAclConnectionChanged(dev.address, true)
                        HidppLiveButtonManager.onLogitechDeviceReturned(this@MainActivity, dev.address, devName)
                        KeyboardReconnectHelper.onLogitechMouseReturned(
                            this@MainActivity,
                            mouseName = devName,
                            isWatchedKeyboardHidConnected = FollowKeyboardController.isWatchedKeyboardInputActive()
                        )
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                        DeviceDiscoveryManager.onAclConnectionChanged(dev.address, false)
                }
                refreshDevicesAsync()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val versionTag = "v${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
        DiagnosticLogBus.init(this, versionTag)
        DiagnosticLogBus.installCrashHandler(this, versionTag)
        prefs = AppPreferences(this)
        coordinator = SwitchCoordinator(this)
        inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager

        loadPrefsToState()

        ContextCompat.registerReceiver(
            this,
            usbPermissionReceiver,
            IntentFilter(UsbHidppTransport.ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            btAclReceiver,
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            },
            ContextCompat.RECEIVER_EXPORTED
        )

        setContent {
            LogiSwitchTheme {
                MainAppScaffold()
            }
        }

        hasBtPermission = checkBtPermissionsGranted()
        if (!hasBtPermission) {
            requestBtPermissions()
        }
        refreshDevicesAsync()
        checkForUpdates(silent = true)
    }

    override fun onStart() {
        super.onStart()
        inputManager.registerInputDeviceListener(this, mainHandler)
    }

    override fun onResume() {
        super.onResume()
        hasBtPermission = checkBtPermissionsGranted()
        isAccessibilityEnabled = checkAccessibilityEnabled() || DiagnosticLogBus.accessibilityActive.value
        refreshDevicesAsync()
    }

    override fun onStop() {
        super.onStop()
        runCatching { inputManager.unregisterInputDeviceListener(this) }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(usbPermissionReceiver) }
        runCatching { unregisterReceiver(btAclReceiver) }
        DiagnosticLogBus.onNextKeyCaptured = null
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshDevicesAsync()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshDevicesAsync()
    override fun onInputDeviceChanged(deviceId: Int) = refreshDevicesAsync()

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            val mappedKey = DefaultRemappableButtons.motionButtonToKeyCode(ev.actionButton)
            if (isCapturingKey && mappedKey != null) {
                val keyName = KeyEvent.keyCodeToString(mappedKey)
                DiagnosticLogBus.recordInput(
                    kind = "MOTION",
                    codeLabel = "BUTTON(${ev.actionButton})->$keyName",
                    detail = "btnState=0x${ev.buttonState.toString(16)}",
                    deviceName = ev.device?.name ?: "Mouse"
                )
                completeCapturedKey(mappedKey, keyName)
                return true
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isCapturingKey && !kr.logiswitch.service.KeyRemapRouter.isPrintableTextKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val keyName = KeyEvent.keyCodeToString(event.keyCode)
                completeCapturedKey(event.keyCode, keyName)
            }
            // Consume DOWN & UP (including KEYCODE_BACK/FORWARD) so auto-detect never exits prematurely
            return true
        }
        if (!checkAccessibilityEnabled() && !kr.logiswitch.service.KeyRemapRouter.isPrintableTextKey(event.keyCode)) {
            val devName = event.device?.name ?: "InApp"
            DiagnosticLogBus.recordInput(
                kind = "KEY",
                codeLabel = "${KeyEvent.keyCodeToString(event.keyCode)} (${event.keyCode})",
                detail = "${if (event.action == KeyEvent.ACTION_DOWN) "DOWN" else "UP"} · scan=${event.scanCode}",
                deviceName = devName
            )
        }
        return super.dispatchKeyEvent(event)
    }

    @Composable
    private fun MainAppScaffold() {
        val logs by DiagnosticLogBus.logs.collectAsState()
        val inputEvents by DiagnosticLogBus.inputEvents.collectAsState()
        val lastCrash by DiagnosticLogBus.lastCrashSummary.collectAsState()
        val lastFollowStatus by DiagnosticLogBus.lastFollowStatus.collectAsState()
        val a11yLive by DiagnosticLogBus.accessibilityActive.collectAsState()
        val hidppLiveConnected by HidppLiveButtonManager.liveConnected.collectAsState()
        val activeDivertedCids by HidppLiveButtonManager.activeDivertedCids.collectAsState()
        val discoveredControls by HidppLiveButtonManager.discoveredControls.collectAsState()
        val liveVerifiedCap by HidppLiveButtonManager.verifiedCapability.collectAsState()
        val liveCurrentHost by HidppLiveButtonManager.currentHostIndex.collectAsState()
        val kbReconnectStatus by KeyboardReconnectHelper.status.collectAsState()
        val effectiveCapability = if (liveVerifiedCap != HidppControlCapability.UNKNOWN) liveVerifiedCap else hidppCapability
        val effectiveConfirmedHost = liveCurrentHost ?: confirmedHostIndex
        val a11yActive = isAccessibilityEnabled || a11yLive

        Scaffold(
            containerColor = LogiColors.Background,
            bottomBar = {
                NavigationBar(
                    containerColor = LogiColors.Card,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.Mouse, contentDescription = "기기") },
                        label = { Text("기기", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                        colors = navItemColors()
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Rounded.TouchApp, contentDescription = "버튼") },
                        label = { Text("버튼", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                        colors = navItemColors()
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Rounded.Settings, contentDescription = "설정") },
                        label = { Text("설정", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                        colors = navItemColors()
                    )
                }
            }
        ) { innerPadding ->
            val contentMod = Modifier.padding(innerPadding)
            when (selectedTab) {
                0 -> DevicesScreen(
                    snapshot = snapshot,
                    channelNames = channelNames,
                    confirmedHostIndex = effectiveConfirmedHost,
                    localDeviceChannelIndex = localDeviceChannelIndex,
                    switchingHostIndex = switchingHostIndex,
                    lastSwitchFeedback = lastSwitchFeedback,
                    hidppCapability = effectiveCapability,
                    hasBtPermission = hasBtPermission,
                    isAccessibilityEnabled = a11yActive,
                    updateAvailable = updateState.updateAvailable,
                    followKeyboardEnabled = followKeyboardEnabled,
                    followKeyboardName = followKeyboardName,
                    followTargetHostIndex = followTargetHostIndex,
                    lastFollowStatus = lastFollowStatus,
                    keyboardAutoReconnectEnabled = keyboardAutoReconnectEnabled,
                    keyboardReconnectStatus = kbReconnectStatus,
                    groupSwitchMode = groupSwitchMode,
                    onRefreshDevices = {
                        refreshDevicesAsync()
                        Toast.makeText(this, "연결된 기기를 다시 확인했습니다", Toast.LENGTH_SHORT).show()
                    },
                    onUpdateIconClick = {
                        selectedTab = 2
                        checkForUpdates(silent = false)
                    },
                    onRequestBtPermission = { requestBtPermissions() },
                    onOpenAccessibilitySettings = { openAccessibilitySettings() },
                    onSwitchHost = { idx -> triggerHostSwitch(idx) },
                    onOpenChannelEditor = { showChannelEditorDialog = true },
                    onOpenDiagnostics = { selectedTab = 2 },
                    onCopyDiagnostics = { copyDiagnosticsToClipboard() },
                    onToggleFollowKeyboard = { enabled ->
                        if (enabled && followTargetHostIndex == null) {
                            Toast.makeText(this, "먼저 키보드가 끊길 때 이동할 대상 채널(1·2·3 또는 순환)을 선택하세요", Toast.LENGTH_SHORT).show()
                        }
                        prefs.followKeyboardEnabled = enabled
                        followKeyboardEnabled = enabled
                        keyboardAutoReconnectEnabled = prefs.keyboardAutoReconnectEnabled
                        DiagnosticLogBus.log("FOLLOW", "UI 설정 변경: 따라가기=${if (enabled) "ON" else "OFF"}, 감시=${prefs.followKeyboardName}, 목표=${prefs.followTargetHostIndex}, 재연결보조=$keyboardAutoReconnectEnabled")
                        if (enabled && prefs.followKeyboardAddress == null) {
                            showFollowKeyboardDialog = true
                        }
                        syncKeyboardReconnectWithSnapshot(snapshot)
                    },
                    onPickFollowKeyboard = { showFollowKeyboardDialog = true },
                    onSelectFollowTargetHost = { idx ->
                        prefs.followTargetHostIndex = idx
                        followTargetHostIndex = idx
                        val label = if (idx == AppPreferences.FOLLOW_TARGET_CYCLE) "순환" else "${idx + 1}번"
                        DiagnosticLogBus.log("FOLLOW", "UI 설정 변경: 따라가기 대상 채널=$label")
                    },
                    onTestFollowSwitch = {
                        Toast.makeText(this, "따라가기 전환 동작 테스트 중...", Toast.LENGTH_SHORT).show()
                        FollowKeyboardController.testFollowSwitchNow(this) { ok, msg ->
                            runOnUiThread {
                                Toast.makeText(this, if (ok) "테스트 성공: $msg" else "테스트 결과: $msg", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onToggleKeyboardAutoReconnect = { enabled ->
                        prefs.keyboardAutoReconnectEnabled = enabled
                        keyboardAutoReconnectEnabled = enabled
                        DiagnosticLogBus.log("KB-RECONNECT", "UI 설정 변경: 한무무 자동 재연결 보조=${if (enabled) "ON" else "OFF"}")
                        if (enabled && prefs.followKeyboardAddress == null) {
                            showFollowKeyboardDialog = true
                        }
                        syncKeyboardReconnectWithSnapshot(snapshot)
                    },
                    onTriggerKeyboardReconnectNow = {
                        val watchedConnected = isWatchedKeyboardConnectedInSnapshot(snapshot)
                        val (_, msg) = KeyboardReconnectHelper.triggerManualReconnectNow(this, watchedConnected)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    },
                    onToggleGroupSwitchMode = { enabled ->
                        prefs.groupSwitchMode = enabled
                        prefs.remapUsesGroupSwitch = enabled
                        groupSwitchMode = enabled
                    },
                    modifier = contentMod
                )

                1 -> ButtonsScreen(
                    remapEnabled = remapEnabled,
                    isAccessibilityEnabled = a11yActive,
                    isCapturingKey = isCapturingKey,
                    hidppLiveConnected = hidppLiveConnected,
                    activeDivertedCids = activeDivertedCids,
                    discoveredControls = discoveredControls,
                    channelNames = channelNames,
                    buttonActions = buttonActions,
                    cidActions = cidActions,
                    customKeyCodes = customKeyCodes,
                    knownCids = knownCids,
                    onToggleRemapEnabled = { enabled ->
                        prefs.remapEnabled = enabled
                        remapEnabled = enabled
                        if (enabled) {
                            HidppLiveButtonManager.syncIfNeeded(this, findConnectedLogiBleAddress())
                        } else {
                            HidppLiveButtonManager.closeSession()
                        }
                    },
                    onOpenAccessibilitySettings = { openAccessibilitySettings() },
                    onSyncHidppNow = {
                        val addr = findConnectedLogiBleAddress()
                        if (addr != null) {
                            Toast.makeText(this, "HID++ 버튼 리스너 연결 및 적용 중...", Toast.LENGTH_SHORT).show()
                            HidppLiveButtonManager.syncIfNeeded(this, addr, forceConnect = true)
                        } else {
                            Toast.makeText(this, "연결된 로지텍 Bluetooth 마우스가 없습니다", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onSelectButtonAction = { keyCode, cid, action ->
                        if (keyCode > 0) {
                            prefs.setButtonAction(keyCode, action)
                        }
                        if (cid != null) {
                            prefs.setCidAction(cid, action)
                            HidppLiveButtonManager.syncIfNeeded(this, findConnectedLogiBleAddress())
                        }
                        reloadButtonActions()
                    },
                    onSelectCidAction = { cid, action ->
                        prefs.setCidAction(cid, action)
                        HidppLiveButtonManager.syncIfNeeded(this, findConnectedLogiBleAddress())
                        reloadButtonActions()
                    },
                    onStartCaptureKey = { startCustomKeyCapture() },
                    onCancelCaptureKey = { cancelCustomKeyCapture() },
                    modifier = contentMod
                )

                2 -> SettingsScreen(
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE,
                    updateState = updateState,
                    channelNames = channelNames,
                    otherPairedBluetooth = snapshot.otherPairedBluetooth,
                    diagnosticLogs = logs,
                    inputEvents = inputEvents,
                    lastCrashSummary = lastCrash,
                    bleDiagRunning = bleDiagRunning,
                    onCheckUpdate = { checkForUpdates(silent = false) },
                    onInstallUpdate = { release -> downloadAndInstallUpdate(release) },
                    onSaveChannelNames = { c1, c2, c3 ->
                        saveChannelNames(c1, c2, c3, localDeviceChannelIndex)
                    },
                    onRunBleDiagnostic = { showBleDiagDialog = true },
                    onRunUsbDiagnostic = { runUsbDiagnostic() },
                    onCopyDiagnostics = { copyDiagnosticsToClipboard() },
                    onClearDiagnostics = {
                        DiagnosticLogBus.clearLogs()
                        DiagnosticLogBus.clearInputEvents()
                        Toast.makeText(this, "진단 기록을 비웠습니다", Toast.LENGTH_SHORT).show()
                    },
                    modifier = contentMod
                )
            }
        }

        if (showChannelEditorDialog) {
            ChannelEditorDialog(
                initialNames = channelNames,
                initialLocalSlot = localDeviceChannelIndex,
                onSave = { c1, c2, c3, localSlot ->
                    saveChannelNames(c1, c2, c3, localSlot)
                    showChannelEditorDialog = false
                },
                onDismiss = { showChannelEditorDialog = false }
            )
        }

        if (showFollowKeyboardDialog) {
            val candidates = (snapshot.allPeripherals.filter { it.bleAddress != null } + snapshot.otherPairedBluetooth)
                .distinctBy { it.bleAddress }
            BluetoothDevicePickerDialog(
                title = "따라갈 블루투스 키보드 선택",
                devices = candidates,
                onSelect = { chosen ->
                    prefs.followKeyboardAddress = chosen.bleAddress
                    prefs.followKeyboardName = chosen.displayName
                    followKeyboardName = chosen.displayName
                    DiagnosticLogBus.log("FOLLOW", "감시 키보드 지정: ${chosen.displayName} (${chosen.bleAddress})")
                    showFollowKeyboardDialog = false
                    syncKeyboardReconnectWithSnapshot(snapshot)
                },
                onDismiss = { showFollowKeyboardDialog = false }
            )
        }

        if (showBleDiagDialog) {
            val candidates = (snapshot.allPeripherals.filter { it.bleAddress != null } + snapshot.otherPairedBluetooth)
                .distinctBy { it.bleAddress }
            BluetoothDevicePickerDialog(
                title = "BLE GATT 진단 대상 선택",
                devices = candidates,
                onSelect = { chosen ->
                    showBleDiagDialog = false
                    val addr = chosen.bleAddress ?: return@BluetoothDevicePickerDialog
                    bleDiagRunning = true
                    DiagnosticLogBus.log("BLE-DIAG", "UI에서 BLE GATT 진단 요청됨: ${chosen.displayName}")
                    Toast.makeText(this, "${chosen.displayName} BLE 진단 시작...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val summary = try {
                            withContext(Dispatchers.IO) {
                                BleHidppTransport.runFullDiagnostic(this@MainActivity, addr)
                            }
                        } catch (t: Throwable) {
                            val err = "BLE 진단 실행 중 예외(${t.javaClass.simpleName}): ${t.message}"
                            DiagnosticLogBus.log("BLE-DIAG", err)
                            err
                        } finally {
                            bleDiagRunning = false
                        }
                        Toast.makeText(this@MainActivity, "BLE 진단 완료 — 진단 결과 복사가 가능합니다", Toast.LENGTH_SHORT).show()
                        DiagnosticLogBus.log("BLE-DIAG", "UI 진단 요약: ${summary.lineSequence().firstOrNull().orEmpty()}")
                    }
                },
                onDismiss = { showBleDiagDialog = false }
            )
        }
    }

    @Composable
    private fun navItemColors() = NavigationBarItemDefaults.colors(
        selectedIconColor = LogiColors.Cyan,
        selectedTextColor = LogiColors.Cyan,
        indicatorColor = LogiColors.Cyan.copy(alpha = 0.14f),
        unselectedIconColor = LogiColors.TextMuted,
        unselectedTextColor = LogiColors.TextMuted
    )

    @Composable
    private fun ChannelEditorDialog(
        initialNames: List<String>,
        initialLocalSlot: Int?,
        onSave: (String, String, String, Int?) -> Unit,
        onDismiss: () -> Unit
    ) {
        var c1 by remember { mutableStateOf(initialNames.getOrElse(0) { "채널 1" }) }
        var c2 by remember { mutableStateOf(initialNames.getOrElse(1) { "채널 2" }) }
        var c3 by remember { mutableStateOf(initialNames.getOrElse(2) { "채널 3" }) }
        var localSlot by remember { mutableStateOf(initialLocalSlot) }

        val tfColors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = LogiColors.Cyan,
            unfocusedBorderColor = LogiColors.Border,
            focusedTextColor = LogiColors.TextPrimary,
            unfocusedTextColor = LogiColors.TextPrimary,
            focusedLabelColor = LogiColors.Cyan,
            unfocusedLabelColor = LogiColors.TextSecondary
        )

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = LogiColors.Card,
            titleContentColor = LogiColors.TextPrimary,
            textContentColor = LogiColors.TextSecondary,
            title = { Text("Easy-Switch 채널 지정·편집", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "마우스 바닥의 1·2·3번에 실제 페어링된 기기 이름을 입력하세요.",
                        fontSize = 12.sp,
                        color = LogiColors.TextSecondary
                    )
                    OutlinedTextField(value = c1, onValueChange = { c1 = it }, label = { Text("1번 채널") }, singleLine = true, colors = tfColors)
                    OutlinedTextField(value = c2, onValueChange = { c2 = it }, label = { Text("2번 채널") }, singleLine = true, colors = tfColors)
                    OutlinedTextField(value = c3, onValueChange = { c3 = it }, label = { Text("3번 채널") }, singleLine = true, colors = tfColors)

                    Text(
                        text = "이 안드로이드 기기가 페어링된 번호 (선택)",
                        fontSize = 12.sp,
                        color = LogiColors.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (idx in 0..2) {
                            val picked = localSlot == idx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (picked) LogiColors.Mint.copy(alpha = 0.18f) else LogiColors.Elevated)
                                    .border(1.dp, if (picked) LogiColors.Mint else LogiColors.Border, RoundedCornerShape(10.dp))
                                    .clickable { localSlot = if (picked) null else idx }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${idx + 1}번",
                                    color = if (picked) LogiColors.Mint else LogiColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onSave(c1, c2, c3, localSlot) }) {
                    Text("저장", color = LogiColors.Cyan, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("취소", color = LogiColors.TextSecondary)
                }
            }
        )
    }

    @Composable
    private fun BluetoothDevicePickerDialog(
        title: String,
        devices: List<LogiDeviceEntry>,
        onSelect: (LogiDeviceEntry) -> Unit,
        onDismiss: () -> Unit
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = LogiColors.Card,
            titleContentColor = LogiColors.TextPrimary,
            textContentColor = LogiColors.TextSecondary,
            title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                if (devices.isEmpty()) {
                    Text("페어링된 블루투스 기기가 없거나 블루투스 권한이 필요합니다.")
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(devices, key = { it.id }) { dev ->
                            val label = if (dev.macSuffix != null) "${dev.displayName} (${dev.macSuffix})" else dev.displayName
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(LogiColors.Elevated)
                                    .clickable { onSelect(dev) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (dev.connected) LogiColors.Mint else LogiColors.TextMuted)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = label,
                                        color = LogiColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (dev.connected) "연결됨" else "미연결",
                                        color = if (dev.connected) LogiColors.Mint else LogiColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("닫기", color = LogiColors.TextSecondary)
                }
            }
        )
    }

    // -------------------------------------------------------------------------
    // Actions & Helpers
    // -------------------------------------------------------------------------
    private fun loadPrefsToState() {
        prefs.bridgeLegacyKeyMappingsToCids()
        channelNames = prefs.getAllChannelNames()
        confirmedHostIndex = prefs.confirmedHostIndex
        localDeviceChannelIndex = prefs.localDeviceChannelIndex
        followKeyboardEnabled = prefs.followKeyboardEnabled
        followKeyboardName = prefs.followKeyboardName
        followTargetHostIndex = prefs.followTargetHostIndex
        keyboardAutoReconnectEnabled = prefs.keyboardAutoReconnectEnabled
        groupSwitchMode = prefs.groupSwitchMode
        remapEnabled = prefs.remapEnabled
        reloadButtonActions()
    }

    private fun saveChannelNames(c1: String, c2: String, c3: String, localSlot: Int?) {
        prefs.setChannelName(0, c1)
        prefs.setChannelName(1, c2)
        prefs.setChannelName(2, c3)
        prefs.localDeviceChannelIndex = localSlot
        channelNames = prefs.getAllChannelNames()
        localDeviceChannelIndex = localSlot
        Toast.makeText(this, "채널 설정이 저장되었습니다", Toast.LENGTH_SHORT).show()
    }

    private fun reloadButtonActions() {
        val customs = prefs.getCustomKeyCodes()
        customKeyCodes = customs
        val allCodes = (DefaultRemappableButtons.presets.map { it.keyCode } + customs).distinct()
        buttonActions = allCodes.associateWith { prefs.getButtonAction(it) }

        val cids = (DefaultRemappableButtons.primaryMouseButtons.mapNotNull { it.hidppCid } + prefs.getKnownCids()).toSet()
        knownCids = cids
        cidActions = cids.associateWith { prefs.getCidAction(it) }
    }

    private fun findConnectedLogiBleAddress(): String? {
        return snapshot.connectedPeripherals.firstOrNull { it.isLogitech && !it.bleAddress.isNullOrBlank() }?.bleAddress
    }

    private fun isWatchedKeyboardConnectedInSnapshot(snap: DeviceDiscoverySnapshot): Boolean {
        val watchedAddr = prefs.followKeyboardAddress?.trim()
        val watchedName = prefs.followKeyboardName.trim()
        return snap.connectedPeripherals.any { dev ->
            (!watchedAddr.isNullOrEmpty() && watchedAddr.equals(dev.bleAddress, ignoreCase = true)) ||
                (watchedName.isNotEmpty() && watchedName != "선택된 키보드 없음" && dev.displayName.equals(watchedName, ignoreCase = true))
        }
    }

    private fun syncKeyboardReconnectWithSnapshot(snap: DeviceDiscoverySnapshot) {
        KeyboardReconnectHelper.syncFromPreferences(
            context = this,
            isWatchedKeyboardHidConnected = isWatchedKeyboardConnectedInSnapshot(snap)
        )
    }

    private fun completeCapturedKey(keyCode: Int, keyName: String) {
        isCapturingKey = false
        DiagnosticLogBus.onNextKeyCaptured = null
        HidppLiveButtonManager.stopCidCapture()
        prefs.addCustomKeyCode(keyCode)
        reloadButtonActions()
        Toast.makeText(this, "버튼 감지됨: $keyName", Toast.LENGTH_SHORT).show()
    }

    private fun refreshDevicesAsync() {
        lifecycleScope.launch {
            runCatching {
                val snap = withContext(Dispatchers.IO) {
                    coordinator.refreshSnapshot()
                }
                snapshot = snap
                val fastCap = coordinator.detectFastCapability(snap)
                if (fastCap == HidppControlCapability.AVAILABLE_USB) {
                    hidppCapability = HidppControlCapability.AVAILABLE_USB
                }
                // Automatically start/sync live 0x1B04 BLE button listener when a Logitech BLE mouse is connected
                val logiEntry = snap.connectedPeripherals
                    .firstOrNull { it.isLogitech && !it.bleAddress.isNullOrBlank() }
                if (logiEntry != null) {
                    HidppLiveButtonManager.syncIfNeeded(
                        this@MainActivity,
                        logiEntry.bleAddress,
                        deviceName = logiEntry.displayName
                    )
                }
                val connectedKbNames = snap.connectedPeripherals
                    .filter { it.deviceRole == kr.logiswitch.data.DeviceRole.KEYBOARD }
                    .map { it.displayName }
                FollowKeyboardController.syncInitialConnectedKeyboards(this@MainActivity, connectedKbNames)
                syncKeyboardReconnectWithSnapshot(snap)
            }.onFailure { t ->
                DiagnosticLogBus.log("SCAN", "기기 새로고침 예외(${t.javaClass.simpleName}): ${t.message}")
            }
        }
    }

    private fun triggerHostSwitch(hostIndex: Int) {
        switchingHostIndex = hostIndex
        val alias = channelNames.getOrElse(hostIndex) { "채널 ${hostIndex + 1}" }
        DiagnosticLogBus.log("UI", "채널 ${hostIndex + 1}번($alias) 버튼 탭됨")
        lastSwitchFeedback = SwitchExecutionFeedback(
            succeeded = false,
            blockedByAndroidOs = false,
            title = "${hostIndex + 1}번 ($alias) 전환 시도 중...",
            detail = "HID++ 2.0 CHANGE_HOST(0x1814) 명령을 전송하고 있습니다."
        )
        lifecycleScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    coordinator.switchToHostDetailed(hostIndex, prefs.groupSwitchMode)
                }
                lastSwitchFeedback = outcome.feedback
                hidppCapability = outcome.detectedCapability
                if (outcome.report.successCount > 0) {
                    confirmedHostIndex = hostIndex
                }
            } catch (t: Throwable) {
                val msg = "전환 실행 중 예기치 않은 오류(${t.javaClass.simpleName}): ${t.message}"
                DiagnosticLogBus.log("SWITCH", msg)
                lastSwitchFeedback = SwitchExecutionFeedback(
                    succeeded = false,
                    blockedByAndroidOs = false,
                    title = "${hostIndex + 1}번 ($alias) 전환 예외",
                    detail = msg,
                    failureStage = "전환 실행",
                    nextAction = "진단 결과를 복사해 공유해 주세요.",
                    bleAttempted = true
                )
            } finally {
                switchingHostIndex = null
            }
            refreshDevicesAsync()
        }
    }

    private fun startCustomKeyCapture() {
        isCapturingKey = true
        // 1) Accessibility KeyEvent capture
        DiagnosticLogBus.onNextKeyCaptured = { keyCode, keyName ->
            runOnUiThread {
                if (isCapturingKey) {
                    completeCapturedKey(keyCode, keyName)
                }
            }
        }
        // 2) HID++ 0x1B04 direct CID capture (captures MX Master 4 top Gesture & Actions Ring!)
        val logiBleAddr = findConnectedLogiBleAddress()
        if (logiBleAddr != null) {
            HidppLiveButtonManager.startCidCapture(this, logiBleAddr) { cid ->
                runOnUiThread {
                    if (isCapturingKey) {
                        isCapturingKey = false
                        DiagnosticLogBus.onNextKeyCaptured = null
                        prefs.addKnownCid(cid)
                        reloadButtonActions()
                        val cidLabel = kr.logiswitch.engine.ReprogControlInfo.describeCidKo(cid)
                        Toast.makeText(this, "감지됨: $cidLabel (CID 0x%04X)".format(cid), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        // 3) Activity dispatchGenericMotionEvent + dispatchKeyEvent active while isCapturingKey == true
    }

    private fun cancelCustomKeyCapture() {
        isCapturingKey = false
        DiagnosticLogBus.onNextKeyCaptured = null
        HidppLiveButtonManager.stopCidCapture()
    }

    private fun checkForUpdates(silent: Boolean) {
        if (updateState.checking || updateState.downloading) return
        updateState = updateState.copy(
            checking = true,
            statusMessage = if (silent) updateState.statusMessage else "최신 버전을 확인하는 중..."
        )
        lifecycleScope.launch {
            val result = AppUpdater.checkLatestRelease(BuildConfig.VERSION_CODE)
            result.onSuccess { check ->
                updateState = updateState.copy(
                    checking = false,
                    updateAvailable = check.updateAvailable,
                    latestRelease = check.release,
                    statusMessage = if (check.updateAvailable) {
                        "새 버전 ${check.release.tagName}을 설치할 수 있습니다"
                    } else if (!silent) {
                        "현재 최신 버전(v${BuildConfig.VERSION_NAME})을 사용 중입니다"
                    } else {
                        null
                    }
                )
            }.onFailure { err ->
                updateState = updateState.copy(
                    checking = false,
                    statusMessage = if (silent) null else "업데이트 확인 실패: ${err.message}"
                )
            }
        }
    }

    private fun downloadAndInstallUpdate(release: ReleaseInfo) {
        if (updateState.downloading) return
        updateState = updateState.copy(
            downloading = true,
            downloadProgress = 0,
            statusMessage = "APK 다운로드 시작..."
        )
        lifecycleScope.launch {
            val res = AppUpdater.downloadApk(this@MainActivity, release) { pct ->
                mainHandler.post {
                    updateState = updateState.copy(downloadProgress = pct)
                }
            }
            res.onSuccess { apkFile ->
                updateState = updateState.copy(
                    downloading = false,
                    downloadProgress = 100,
                    statusMessage = "검증 완료! 설치 화면을 엽니다."
                )
                if (AppUpdater.canInstallPackages(this@MainActivity)) {
                    launchApkInstaller(apkFile)
                } else {
                    pendingInstallApk = apkFile
                    Toast.makeText(
                        this@MainActivity,
                        "'출처를 알 수 없는 앱 설치'를 허용해 주세요",
                        Toast.LENGTH_LONG
                    ).show()
                    installPermissionLauncher.launch(
                        AppUpdater.createInstallPermissionIntent(this@MainActivity)
                    )
                }
            }.onFailure { err ->
                updateState = updateState.copy(
                    downloading = false,
                    statusMessage = "다운로드 실패: ${err.message}"
                )
                Toast.makeText(this@MainActivity, "업데이트 실패: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        runCatching {
            startActivity(AppUpdater.createInstallApkIntent(this, apkFile))
        }.onFailure { err ->
            Toast.makeText(this, "설치 화면 열기 실패: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun runUsbDiagnostic() {
        Toast.makeText(this, "USB-C 수신기 확인 중...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            val receivers = UsbHidppTransport.listConnectedReceivers(this@MainActivity)
            if (receivers.isEmpty()) {
                DiagnosticLogBus.log("USB-DIAG", "연결된 Logitech USB 수신기(VID 0x046D) 없음")
            } else {
                receivers.forEach { dev ->
                    val hasPerm = UsbHidppTransport.hasPermission(this@MainActivity, dev)
                    DiagnosticLogBus.log(
                        "USB-DIAG",
                        "감지: ${UsbHidppTransport.describeReceiver(dev)} VID=0x%04X PID=0x%04X iface=${dev.interfaceCount} 권한=$hasPerm".format(
                            dev.vendorId, dev.productId
                        )
                    )
                    if (!hasPerm) {
                        UsbHidppTransport.requestPermission(this@MainActivity, dev)
                    }
                }
                UsbHidppTransport.scanPairedSlots(this@MainActivity, logWhenEmpty = true)
            }
            withContext(Dispatchers.Main) { refreshDevicesAsync() }
        }
    }

    private fun copyDiagnosticsToClipboard() {
        val rawReport = buildString {
            val liveCap = HidppLiveButtonManager.verifiedCapability.value
            val effectiveCap = if (liveCap != HidppControlCapability.UNKNOWN) liveCap else hidppCapability
            val proto = HidppLiveButtonManager.verifiedProtocolVersion.value
            val capText = if (proto != null) "$effectiveCap ($proto)" else "$effectiveCap"
            appendLine("=== LogiSwitch v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) ===")
            appendLine("HID++ 제어 상태: $capText")
            appendLine("연결된 외부 기기: ${snapshot.connectedPeripherals.joinToString { "${it.displayName}(${it.transportKind.shortBadge})" }.ifEmpty { "없음" }}")
            appendLine("커버/내장 입력장치: ${snapshot.coverAndTouchpadDevices.joinToString { it.displayName }.ifEmpty { "없음" }}")
            appendLine("대기 중 기기: ${snapshot.disconnectedPeripherals.joinToString { it.displayName }.ifEmpty { "없음" }}")
            val kbStatus = KeyboardReconnectHelper.status.value
            appendLine("한무무 자동 재연결 보조: 활성=${prefs.keyboardAutoReconnectEnabled}, 상태=${kbStatus.state.badgeKo}, 최근결과=${kbStatus.lastResult ?: "없음"}")
            val activeKeyMappings = buttonActions.filterValues { it != MappedAction.NONE }
                .entries.joinToString { (code, act) -> "${KeyEvent.keyCodeToString(code)}->${act.key}" }
            val activeCidMappings = cidActions.filterValues { it != MappedAction.NONE }
                .entries.joinToString { (cid, act) -> "CID(0x%04X)->${act.key}".format(cid) }
            val combinedMappings = listOf(activeKeyMappings, activeCidMappings).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { "없음" }
            appendLine("버튼 매핑: 활성=${prefs.remapEnabled}, 접근성=${checkAccessibilityEnabled() || DiagnosticLogBus.accessibilityActive.value}, 지정=[$combinedMappings]")
            val crash = DiagnosticLogBus.lastCrashSummary.value
            if (!crash.isNullOrBlank()) {
                appendLine()
                appendLine("--- 직전 비정상 종료 복구 기록 ---")
                appendLine(crash)
            }
            val trace = DiagnosticLogBus.lastSwitchTrace.value
            if (!trace.isNullOrBlank()) {
                appendLine()
                appendLine("--- 최근 전환 시도 추적 ---")
                appendLine(trace)
            }
            appendLine()
            appendLine("--- 실시간 입력 모니터 ---")
            val inputs = DiagnosticLogBus.inputEvents.value
            if (inputs.isEmpty()) {
                appendLine("(기록 없음)")
            } else {
                inputs.take(30).forEach { e ->
                    appendLine("[${e.timestamp}][${e.kind}] ${e.codeLabel} | ${e.detail} | ${e.deviceName}")
                }
            }
            appendLine()
            appendLine("--- 진단 로그 ---")
            appendLine(DiagnosticLogBus.fullLogText().ifBlank { "(기록 없음)" })
        }
        val redacted = DiagnosticLogBus.redactIdentifiers(rawReport)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("LogiSwitch Diagnostics", redacted))
        Toast.makeText(this, "진단 결과가 클립보드에 복사되었습니다", Toast.LENGTH_SHORT).show()
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun checkAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, LogiSwitchAccessibilityService::class.java).flattenToString()
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun checkBtPermissionsGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestBtPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            ).filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (needed.isNotEmpty()) {
                btPermissionLauncher.launch(needed.toTypedArray())
            }
        }
    }
}
