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

enum class HidppControlCapability {
    UNKNOWN,
    AVAILABLE_USB,
    AVAILABLE_BLE,
    BLOCKED_BY_ANDROID_BLE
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
    val hint: String
)

object DefaultRemappableButtons {
    val primaryMouseButtons: List<RemappableButtonSpec> = listOf(
        RemappableButtonSpec(KeyEvent.KEYCODE_FORWARD, "사이드 앞 버튼", "마우스 왼쪽 앞 버튼"),
        RemappableButtonSpec(KeyEvent.KEYCODE_BACK, "사이드 뒤 버튼", "마우스 왼쪽 뒤 버튼"),
        RemappableButtonSpec(KeyEvent.KEYCODE_BUTTON_THUMBL, "엄지(제스처) 버튼", "엄지 받침 하단 버튼"),
        RemappableButtonSpec(KeyEvent.KEYCODE_BUTTON_3, "가운데 휠 클릭", "스크롤 휠 버튼 클릭")
    )

    val presets: List<RemappableButtonSpec> = primaryMouseButtons + listOf(
        RemappableButtonSpec(KeyEvent.KEYCODE_BUTTON_1, "보조 버튼 1", "추가 마우스 버튼 1"),
        RemappableButtonSpec(KeyEvent.KEYCODE_BUTTON_2, "보조 버튼 2", "추가 마우스 버튼 2"),
        RemappableButtonSpec(KeyEvent.KEYCODE_EXPLORER, "탐색 / 제스처 키", "제스처 보조 입력"),
        RemappableButtonSpec(KeyEvent.KEYCODE_APP_SWITCH, "앱 전환 키", "앱 전환 보조 입력"),
        RemappableButtonSpec(KeyEvent.KEYCODE_SEARCH, "검색 / 액션 키", "검색 보조 입력")
    )
}

data class InputEventEntry(
    val timestamp: String,
    val kind: String, // "KEY" or "MOTION"
    val codeLabel: String,
    val detail: String,
    val deviceName: String
)
