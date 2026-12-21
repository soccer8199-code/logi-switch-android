package kr.logiswitch.data

import android.view.KeyEvent

enum class TransportKind(val labelKo: String, val shortBadge: String) {
    BLE("Bluetooth", "Bluetooth"),
    USB_RECEIVER("USB-C Bolt", "USB-C"),
    INPUT_LIVE("연결된 입력 장치", "연결됨")
}

enum class DeviceRole(val labelKo: String) {
    MOUSE("마우스"),
    KEYBOARD("키보드"),
    TOUCHPAD("터치패드"),
    COVER_KEYBOARD("커버 키보드"),
    OTHER("입력 기기")
}

enum class HidppControlCapability(val labelKo: String) {
    UNKNOWN("미확인"),
    AVAILABLE_USB("USB-C HID++"),
    BLE_VENDOR_HIDPP("BLE Vendor HID++"),
    AVAILABLE_BLE("BLE HID++"),
    BLOCKED_BY_ANDROID_BLE("BLE HID++ 미노출")
}

data class SwitchExecutionFeedback(
    val succeeded: Boolean,
    val blockedByAndroidOs: Boolean = false,
    val title: String,
    val detail: String,
    val failureStage: String? = null,
    val nextAction: String? = null,
    val bleAttempted: Boolean = false
)

data class LogiDeviceEntry(
    val id: String, // "ble:<MAC>", "usb:<deviceId>:slot:<1..6>", or "input:<descriptorOrId>"
    val displayName: String,
    val subtitle: String,
    val transportKind: TransportKind,
    val deviceRole: DeviceRole = DeviceRole.OTHER,
    val isLogitech: Boolean = false,
    val isInputPeripheral: Boolean = true,
    val isCoverOrTouchpad: Boolean = false,
    val macSuffix: String? = null,
    val bleAddress: String? = null,
    val usbDeviceName: String? = null,
    val usbSlotIndex: Int = 0xFF,
    val currentHostIndex: Int? = null,
    val hostCount: Int? = null,
    val connected: Boolean = false,
    val btConfirmedConnected: Boolean = false,
    val selectedForGroup: Boolean = true
)

data class DeviceDiscoverySnapshot(
    val connectedPeripherals: List<LogiDeviceEntry> = emptyList(),
    val disconnectedPeripherals: List<LogiDeviceEntry> = emptyList(),
    val coverAndTouchpadDevices: List<LogiDeviceEntry> = emptyList(),
    val otherPairedBluetooth: List<LogiDeviceEntry> = emptyList()
) {
    val allPeripherals: List<LogiDeviceEntry>
        get() = connectedPeripherals + disconnectedPeripherals

    val allDevices: List<LogiDeviceEntry>
        get() = connectedPeripherals + disconnectedPeripherals + coverAndTouchpadDevices + otherPairedBluetooth
}

enum class MappedAction(val key: String, val labelKo: String) {
    NONE("none", "기본 동작 유지"),
    SWITCH_HOST_1("host_1", "1번 기기 전환"),
    SWITCH_HOST_2("host_2", "2번 기기 전환"),
    SWITCH_HOST_3("host_3", "3번 기기 전환"),
    CYCLE_NEXT_HOST("host_cycle", "기기 순환 전환 (1→2→3)"),
    SYSTEM_BACK("sys_back", "뒤로가기"),
    SYSTEM_HOME("sys_home", "홈 화면"),
    SYSTEM_RECENTS("sys_recents", "최근 앱"),
    SYSTEM_SPLIT_SCREEN("sys_split", "화면 분할"),
    SYSTEM_NOTIFICATIONS("sys_notif", "알림창 열기");

    fun labelWithChannels(channelNames: List<String>): String {
        val ch1 = channelNames.getOrElse(0) { "채널 1" }
        val ch2 = channelNames.getOrElse(1) { "채널 2" }
        val ch3 = channelNames.getOrElse(2) { "채널 3" }
        return when (this) {
            SWITCH_HOST_1 -> "1번 기기 전환 ($ch1)"
            SWITCH_HOST_2 -> "2번 기기 전환 ($ch2)"
            SWITCH_HOST_3 -> "3번 기기 전환 ($ch3)"
            else -> labelKo
        }
    }

    fun shortBadgeWithChannels(channelNames: List<String>): String {
        val ch1 = channelNames.getOrElse(0) { "채널 1" }
        val ch2 = channelNames.getOrElse(1) { "채널 2" }
        val ch3 = channelNames.getOrElse(2) { "채널 3" }
        return when (this) {
            NONE -> "기본 동작"
            SWITCH_HOST_1 -> "1 · $ch1"
            SWITCH_HOST_2 -> "2 · $ch2"
            SWITCH_HOST_3 -> "3 · $ch3"
            CYCLE_NEXT_HOST -> "기기 순환"
            else -> labelKo
        }
    }

    companion object {
        val primaryChoices: List<MappedAction> = listOf(
            SWITCH_HOST_1,
            SWITCH_HOST_2,
            SWITCH_HOST_3,
            CYCLE_NEXT_HOST,
            NONE
        )

        val systemChoices: List<MappedAction> = listOf(
            SYSTEM_BACK,
            SYSTEM_HOME,
            SYSTEM_RECENTS,
            SYSTEM_SPLIT_SCREEN,
            SYSTEM_NOTIFICATIONS
        )

        fun fromKey(key: String?): MappedAction = entries.firstOrNull { it.key == key } ?: NONE
    }
}

data class RemappableButtonSpec(
    val keyCode: Int,
    val labelKo: String,
    val hint: String,
    val hidppCid: Int? = null
)

object DefaultRemappableButtons {
    // Verified real MX Master 4 0x1B04 CIDs (Tab S9 Ultra live dump):
    // 0x0052=Middle, 0x0053=Back, 0x0056=Forward, 0x00C3=Top Gesture, 0x00C4=SmartShift, 0x01A0=Thumb Haptic/Actions Ring
    const val VIRTUAL_KEYCODE_TOP_GESTURE = -1001
    const val VIRTUAL_KEYCODE_SMART_SHIFT = -1002

    val primaryMouseButtons: List<RemappableButtonSpec> = listOf(
        RemappableButtonSpec(
            keyCode = VIRTUAL_KEYCODE_TOP_GESTURE,
            labelKo = "제스처 버튼 (앞·뒤 키 위)",
            hint = "MX Master 4 좌측 제스처 키 · HID++ 0x00C3",
            hidppCid = 0x00C3
        ),
        RemappableButtonSpec(
            keyCode = KeyEvent.KEYCODE_FORWARD,
            labelKo = "사이드 앞 버튼",
            hint = "마우스 왼쪽 앞 버튼 · HID++ 0x0056",
            hidppCid = 0x0056
        ),
        RemappableButtonSpec(
            keyCode = KeyEvent.KEYCODE_BACK,
            labelKo = "사이드 뒤 버튼",
            hint = "마우스 왼쪽 뒤 버튼 · HID++ 0x0053",
            hidppCid = 0x0053
        ),
        RemappableButtonSpec(
            keyCode = KeyEvent.KEYCODE_BUTTON_THUMBL,
            labelKo = "엄지 햅틱 패널 (Actions Ring)",
            hint = "MX Master 4 엄지 받침대 · HID++ 0x01A0",
            hidppCid = 0x01A0
        ),
        RemappableButtonSpec(
            keyCode = KeyEvent.KEYCODE_BUTTON_3,
            labelKo = "가운데 휠 클릭",
            hint = "스크롤 휠 버튼 클릭 · HID++ 0x0052",
            hidppCid = 0x0052
        ),
        RemappableButtonSpec(
            keyCode = VIRTUAL_KEYCODE_SMART_SHIFT,
            labelKo = "휠 모드 전환 (SmartShift)",
            hint = "휠 아래 모드 전환 버튼 · HID++ 0x00C4",
            hidppCid = 0x00C4
        )
    )

    val presets: List<RemappableButtonSpec> = primaryMouseButtons + listOf(
        RemappableButtonSpec(KeyEvent.KEYCODE_BUTTON_1, "보조 버튼 1", "추가 마우스 버튼 1"),
        RemappableButtonSpec(KeyEvent.KEYCODE_BUTTON_2, "보조 버튼 2", "추가 마우스 버튼 2"),
        RemappableButtonSpec(KeyEvent.KEYCODE_EXPLORER, "탐색 / 제스처 키", "제스처 보조 입력"),
        RemappableButtonSpec(KeyEvent.KEYCODE_APP_SWITCH, "앱 전환 키", "앱 전환 보조 입력"),
        RemappableButtonSpec(KeyEvent.KEYCODE_SEARCH, "검색 / 액션 키", "검색 보조 입력")
    )

    fun motionButtonToKeyCode(actionButton: Int): Int? = when (actionButton) {
        android.view.MotionEvent.BUTTON_FORWARD -> KeyEvent.KEYCODE_FORWARD
        android.view.MotionEvent.BUTTON_BACK -> KeyEvent.KEYCODE_BACK
        android.view.MotionEvent.BUTTON_TERTIARY -> KeyEvent.KEYCODE_BUTTON_3
        android.view.MotionEvent.BUTTON_STYLUS_PRIMARY -> KeyEvent.KEYCODE_BUTTON_1
        android.view.MotionEvent.BUTTON_STYLUS_SECONDARY -> KeyEvent.KEYCODE_BUTTON_2
        else -> null
    }
}

data class InputEventEntry(
    val timestamp: String,
    val kind: String, // "KEY" or "MOTION"
    val codeLabel: String,
    val detail: String,
    val deviceName: String
)
