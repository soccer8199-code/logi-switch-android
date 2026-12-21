package kr.logiswitch.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tablet
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.logiswitch.data.DeviceDiscoverySnapshot
import kr.logiswitch.data.DeviceRole
import kr.logiswitch.data.HidppControlCapability
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.SwitchExecutionFeedback
import kr.logiswitch.data.TransportKind
import kr.logiswitch.transport.KeyboardReconnectState
import kr.logiswitch.transport.KeyboardReconnectStatus
import kr.logiswitch.ui.components.MxMasterHeroIllustration
import kr.logiswitch.ui.theme.LogiColors

@Composable
fun DevicesScreen(
    snapshot: DeviceDiscoverySnapshot,
    channelNames: List<String>,
    confirmedHostIndex: Int?,
    localDeviceChannelIndex: Int?,
    switchingHostIndex: Int?,
    lastSwitchFeedback: SwitchExecutionFeedback?,
    hidppCapability: HidppControlCapability,
    hasBtPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    updateAvailable: Boolean,
    followKeyboardEnabled: Boolean,
    followKeyboardName: String,
    followTargetHostIndex: Int?,
    lastFollowStatus: String?,
    keyboardAutoReconnectEnabled: Boolean,
    keyboardReconnectStatus: KeyboardReconnectStatus,
    groupSwitchMode: Boolean,
    onRefreshDevices: () -> Unit,
    onUpdateIconClick: () -> Unit,
    onRequestBtPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onSwitchHost: (Int) -> Unit,
    onOpenChannelEditor: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onToggleFollowKeyboard: (Boolean) -> Unit,
    onPickFollowKeyboard: () -> Unit,
    onSelectFollowTargetHost: (Int) -> Unit,
    onTestFollowSwitch: () -> Unit,
    onToggleKeyboardAutoReconnect: (Boolean) -> Unit,
    onTriggerKeyboardReconnectNow: () -> Unit,
    onToggleGroupSwitchMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var coverSectionExpanded by remember { mutableStateOf(false) }

    val connectedLogiHero = snapshot.connectedPeripherals.firstOrNull {
        it.isLogitech && it.deviceRole == DeviceRole.MOUSE
    } ?: snapshot.connectedPeripherals.firstOrNull { it.isLogitech }

    val pairedLogiFallback = snapshot.disconnectedPeripherals.firstOrNull {
        it.isLogitech && it.deviceRole == DeviceRole.MOUSE
    } ?: snapshot.disconnectedPeripherals.firstOrNull { it.isLogitech }

    val heroDevice = connectedLogiHero ?: pairedLogiFallback
    val heroConnected = connectedLogiHero != null

    val otherConnectedPeripherals = snapshot.connectedPeripherals.filter { it.id != heroDevice?.id }
    val disconnectedPeripherals = snapshot.disconnectedPeripherals.filter { it.id != heroDevice?.id }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(LogiColors.Background),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Top Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LogiSwitch",
                    color = LogiColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    modifier = Modifier.weight(1f)
                )

                IconButton(onClick = onRefreshDevices) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "기기 새로고침",
                        tint = LogiColors.TextSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Box {
                    IconButton(onClick = onUpdateIconClick) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = "업데이트 확인",
                            tint = if (updateAvailable) LogiColors.Cyan else LogiColors.TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    if (updateAvailable) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 8.dp, end = 8.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(LogiColors.Mint)
                        )
                    }
                }
            }
        }

        // 2. Compact Permission Banner (hidden automatically when both are granted)
        if (!hasBtPermission || !isAccessibilityEnabled) {
            item {
                PermissionCompactBanner(
                    hasBtPermission = hasBtPermission,
                    isAccessibilityEnabled = isAccessibilityEnabled,
                    onRequestBtPermission = onRequestBtPermission,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings
                )
            }
        }

        // 3. Empty live-connection notice when zero external mice/keyboards are currently connected
        if (snapshot.connectedPeripherals.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(LogiColors.Card)
                        .border(1.dp, LogiColors.Border, RoundedCornerShape(16.dp))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(LogiColors.TextMuted)
                        )
                        Text(
                            text = "현재 연결된 외부 마우스·키보드가 없습니다. 기기를 연결하면 자동으로 표시됩니다.",
                            color = LogiColors.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    }
                }
            }
        }

        // 4. MX Master 4 Hero Card + Easy-Switch 1·2·3
        item {
            MxMasterHeroCard(
                heroDevice = heroDevice,
                connected = heroConnected,
                channelNames = channelNames,
                confirmedHostIndex = confirmedHostIndex,
                localDeviceChannelIndex = localDeviceChannelIndex,
                switchingHostIndex = switchingHostIndex,
                lastSwitchFeedback = lastSwitchFeedback,
                hidppCapability = hidppCapability,
                onSwitchHost = onSwitchHost,
                onOpenChannelEditor = onOpenChannelEditor,
                onOpenDiagnostics = onOpenDiagnostics,
                onCopyDiagnostics = onCopyDiagnostics
            )
        }

        // 5. Other Currently Connected External Mice / Keyboards
        if (otherConnectedPeripherals.isNotEmpty()) {
            item {
                Text(
                    text = "지금 연결된 외부 기기",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            items(otherConnectedPeripherals, key = { it.id }) { dev ->
                PeripheralStatusCard(device = dev, dimmed = false)
            }
        }

        // 6. Keyboard Sync Card (Real-time connection status + guardrails + 1/2/3/Cycle + Test button)
        item {
            val watchedKeyboardConnected = snapshot.connectedPeripherals.any { dev ->
                dev.displayName.equals(followKeyboardName, ignoreCase = true)
            }
            KeyboardSyncCard(
                channelNames = channelNames,
                currentDeviceChannelIndex = confirmedHostIndex ?: localDeviceChannelIndex,
                followKeyboardEnabled = followKeyboardEnabled,
                followKeyboardName = followKeyboardName,
                watchedKeyboardConnected = watchedKeyboardConnected,
                followTargetHostIndex = followTargetHostIndex,
                lastFollowStatus = lastFollowStatus,
                keyboardAutoReconnectEnabled = keyboardAutoReconnectEnabled,
                keyboardReconnectStatus = keyboardReconnectStatus,
                groupSwitchMode = groupSwitchMode,
                onToggleFollowKeyboard = onToggleFollowKeyboard,
                onPickFollowKeyboard = onPickFollowKeyboard,
                onSelectFollowTargetHost = onSelectFollowTargetHost,
                onTestFollowSwitch = onTestFollowSwitch,
                onToggleKeyboardAutoReconnect = onToggleKeyboardAutoReconnect,
                onTriggerKeyboardReconnectNow = onTriggerKeyboardReconnectNow,
                onToggleGroupSwitchMode = onToggleGroupSwitchMode
            )
        }

        // 7. Separated Tablet Cover / Built-in Touchpad Section (Book Cover Keyboard, sec_touchpad_pogo)
        if (snapshot.coverAndTouchpadDevices.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(LogiColors.Card)
                        .border(1.dp, LogiColors.Border, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { coverSectionExpanded = !coverSectionExpanded },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tablet,
                            contentDescription = null,
                            tint = LogiColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "태블릿 커버 · 내장 입력장치 (${snapshot.coverAndTouchpadDevices.size})",
                            color = LogiColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (coverSectionExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = LogiColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = coverSectionExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            snapshot.coverAndTouchpadDevices.forEach { dev ->
                                PeripheralStatusCard(device = dev, dimmed = true)
                            }
                        }
                    }
                }
            }
        }

        // 8. Disconnected Paired External Input Devices (muted section)
        if (disconnectedPeripherals.isNotEmpty()) {
            item {
                Text(
                    text = "연결 대기 중 (미연결)",
                    color = LogiColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }
            items(disconnectedPeripherals, key = { it.id }) { dev ->
                PeripheralStatusCard(device = dev, dimmed = true)
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}

@Composable
private fun PermissionCompactBanner(
    hasBtPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    onRequestBtPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(LogiColors.Elevated)
            .border(1.dp, LogiColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!hasBtPermission) {
            PermissionPill(
                icon = Icons.Rounded.Bluetooth,
                label = "블루투스 권한",
                onClick = onRequestBtPermission,
                modifier = Modifier.weight(1f)
            )
        }
        if (!isAccessibilityEnabled) {
            PermissionPill(
                icon = Icons.Rounded.AccessibilityNew,
                label = "접근성(버튼 매핑) 켜기",
                onClick = onOpenAccessibilitySettings,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PermissionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(LogiColors.Card)
            .border(1.dp, LogiColors.Amber.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LogiColors.Amber,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            color = LogiColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MxMasterHeroCard(
    heroDevice: LogiDeviceEntry?,
    connected: Boolean,
    channelNames: List<String>,
    confirmedHostIndex: Int?,
    localDeviceChannelIndex: Int?,
    switchingHostIndex: Int?,
    lastSwitchFeedback: SwitchExecutionFeedback?,
    hidppCapability: HidppControlCapability,
    onSwitchHost: (Int) -> Unit,
    onOpenChannelEditor: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCopyDiagnostics: () -> Unit
) {
    val deviceTitle = heroDevice?.displayName ?: "MX Master 4"
    val localConnText = when {
        connected && heroDevice?.transportKind == TransportKind.USB_RECEIVER -> "현재 기기에 연결됨 (USB-C Bolt)"
        connected && heroDevice?.transportKind == TransportKind.BLE -> "현재 기기에 연결됨 (Bluetooth)"
        connected -> "현재 기기에 연결됨"
        else -> "미연결"
    }
    val channelStatusText = when {
        confirmedHostIndex != null -> "확인된 채널: ${confirmedHostIndex + 1}번 (${channelNames.getOrElse(confirmedHostIndex) { "" }})"
        localDeviceChannelIndex != null -> "지정된 이 기기 채널: ${localDeviceChannelIndex + 1}번 (실제 전환 미확인)"
        else -> "활성 채널 미확인"
    }
    val statusDotColor = if (connected) LogiColors.Mint else LogiColors.TextMuted
    val cardBorder = if (connected) LogiColors.Cyan.copy(alpha = 0.35f) else LogiColors.Border

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(LogiColors.Card)
            .border(1.dp, cardBorder, RoundedCornerShape(22.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero header row: Illustration + Name + Local Connection Badge + Channel Verification Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MxMasterHeroIllustration(
                connected = connected,
                modifier = Modifier.size(width = 74.dp, height = 84.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = deviceTitle,
                    color = LogiColors.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (connected) LogiColors.Mint.copy(alpha = 0.14f)
                            else LogiColors.Elevated
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = localConnText,
                        color = if (connected) LogiColors.Mint else LogiColors.TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = channelStatusText,
                    color = if (confirmedHostIndex != null) LogiColors.Cyan else LogiColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }

        // Easy-Switch 1 · 2 · 3 Header + Direct Edit Button
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Easy-Switch 기기 전환",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(LogiColors.Elevated)
                        .clickable(onClick = onOpenChannelEditor)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = LogiColors.Cyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "채널 지정·편집",
                        color = LogiColors.Cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (index in 0..2) {
                    // Only highlight when genuinely confirmed via HID++ (NO arbitrary default highlight!)
                    val isConfirmedActive = confirmedHostIndex == index
                    val isLocalSlot = localDeviceChannelIndex == index
                    val isBusy = switchingHostIndex == index
                    val alias = channelNames.getOrElse(index) { "채널 ${index + 1}" }

                    val bg = when {
                        isConfirmedActive -> LogiColors.Cyan.copy(alpha = 0.16f)
                        isLocalSlot -> LogiColors.Mint.copy(alpha = 0.10f)
                        else -> LogiColors.Elevated
                    }
                    val border = when {
                        isConfirmedActive -> LogiColors.Cyan
                        isLocalSlot -> LogiColors.Mint.copy(alpha = 0.55f)
                        else -> LogiColors.Border
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(bg)
                            .border(if (isConfirmedActive) 1.5.dp else 1.dp, border, RoundedCornerShape(16.dp))
                            .clickable(enabled = switchingHostIndex == null) { onSwitchHost(index) }
                            .padding(vertical = 14.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (isConfirmedActive) LogiColors.Cyan else LogiColors.Card),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = if (isConfirmedActive) LogiColors.Background else LogiColors.Cyan
                                )
                            } else {
                                Text(
                                    text = "${index + 1}",
                                    color = if (isConfirmedActive) Color(0xFF061620) else LogiColors.TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Text(
                            text = alias,
                            color = if (isConfirmedActive) LogiColors.TextPrimary else LogiColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (isConfirmedActive) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                        if (isLocalSlot) {
                            Text(
                                text = "이 기기",
                                color = LogiColors.Mint,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            Text(
                text = "안내: 마우스 바닥 Easy-Switch 1·2·3번의 실제 페어링 순서와 맞춰 이름을 지정하세요.",
                color = LogiColors.TextMuted,
                fontSize = 11.sp
            )
        }

        // Honest switch feedback or OS BLE HID++ restriction diagnostic banner
        if (lastSwitchFeedback != null) {
            val isBlocked = lastSwitchFeedback.blockedByAndroidOs || hidppCapability == HidppControlCapability.BLOCKED_BY_ANDROID_BLE
            val accent = when {
                lastSwitchFeedback.succeeded -> LogiColors.Mint
                isBlocked -> LogiColors.Amber
                else -> LogiColors.Coral
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.10f))
                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!lastSwitchFeedback.succeeded) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = lastSwitchFeedback.title,
                        color = accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = lastSwitchFeedback.detail,
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                if (!lastSwitchFeedback.nextAction.isNullOrBlank()) {
                    Text(
                        text = "다음 조치: ${lastSwitchFeedback.nextAction}",
                        color = LogiColors.TextPrimary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                if (!lastSwitchFeedback.succeeded) {
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = "진단 결과 복사",
                            color = LogiColors.Cyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable(onClick = onCopyDiagnostics)
                        )
                        Text(
                            text = "상세 진단 열기 →",
                            color = LogiColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(onClick = onOpenDiagnostics)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PeripheralStatusCard(
    device: LogiDeviceEntry,
    dimmed: Boolean
) {
    val icon = when (device.deviceRole) {
        DeviceRole.MOUSE -> Icons.Rounded.Mouse
        DeviceRole.KEYBOARD, DeviceRole.COVER_KEYBOARD -> Icons.Rounded.Keyboard
        DeviceRole.TOUCHPAD -> Icons.Rounded.TouchApp
        DeviceRole.OTHER -> if (device.transportKind == TransportKind.USB_RECEIVER) {
            Icons.Rounded.Usb
        } else {
            Icons.Rounded.Bluetooth
        }
    }

    val badgeLabel = when {
        device.connected && device.transportKind == TransportKind.USB_RECEIVER -> "연결됨 (USB-C)"
        device.connected && device.transportKind == TransportKind.BLE -> "연결됨 (Bluetooth)"
        device.connected -> "연결됨"
        else -> "미연결"
    }

    val displayTitle = if (device.macSuffix != null) {
        "${device.displayName} (${device.macSuffix})"
    } else {
        device.displayName
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.62f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (dimmed) LogiColors.Card else LogiColors.Elevated)
            .border(
                width = 1.dp,
                color = if (device.connected && !dimmed) LogiColors.Mint.copy(alpha = 0.35f) else LogiColors.Border,
                shape = RoundedCornerShape(16.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (device.connected) LogiColors.Card else LogiColors.Background),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = device.deviceRole.labelKo,
                tint = if (device.connected && !dimmed) LogiColors.Cyan else LogiColors.TextMuted,
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayTitle,
                color = LogiColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (device.connected) LogiColors.Mint else LogiColors.TextMuted)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${device.deviceRole.labelKo} · $badgeLabel",
                    color = if (device.connected && !dimmed) LogiColors.Mint else LogiColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun KeyboardSyncCard(
    channelNames: List<String>,
    currentDeviceChannelIndex: Int?,
    followKeyboardEnabled: Boolean,
    followKeyboardName: String,
    watchedKeyboardConnected: Boolean,
    followTargetHostIndex: Int?,
    lastFollowStatus: String?,
    keyboardAutoReconnectEnabled: Boolean,
    keyboardReconnectStatus: KeyboardReconnectStatus,
    groupSwitchMode: Boolean,
    onToggleFollowKeyboard: (Boolean) -> Unit,
    onPickFollowKeyboard: () -> Unit,
    onSelectFollowTargetHost: (Int) -> Unit,
    onTestFollowSwitch: () -> Unit,
    onToggleKeyboardAutoReconnect: (Boolean) -> Unit,
    onTriggerKeyboardReconnectNow: () -> Unit,
    onToggleGroupSwitchMode: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(LogiColors.Card)
            .border(1.dp, LogiColors.Border, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "키보드 연동",
            color = LogiColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )

        // Row 1: 한무무 키보드 따라가기
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "한무무 키보드 따라가기",
                    color = LogiColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                val connTag = if (followKeyboardName != "선택된 키보드 없음") {
                    if (watchedKeyboardConnected) "● 연결됨" else "○ 대기 중"
                } else {
                    ""
                }
                Text(
                    text = if (followKeyboardEnabled) {
                        "감시 중: $followKeyboardName $connTag · 이 기기에서 끊길 때 마우스 전환".trim()
                    } else {
                        "키보드가 이 기기에서 끊기면 → 마우스를 지정 채널로 자동 전환"
                    },
                    color = if (followKeyboardEnabled && watchedKeyboardConnected) LogiColors.Mint else LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
            Switch(
                checked = followKeyboardEnabled,
                onCheckedChange = onToggleFollowKeyboard,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF061620),
                    checkedTrackColor = LogiColors.Mint,
                    uncheckedThumbColor = LogiColors.TextSecondary,
                    uncheckedTrackColor = LogiColors.Elevated
                )
            )
        }

        // Prominent warning banner when Follow is ON but watched keyboard is NOT currently connected
        if (followKeyboardEnabled && !watchedKeyboardConnected) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(LogiColors.Amber.copy(alpha = 0.12f))
                    .border(1.dp, LogiColors.Amber.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "○ 한무무 미연결 — 먼저 키보드를 이 기기에 연결해야 이탈 감지가 작동합니다",
                    color = LogiColors.Amber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 15.sp
                )
            }
        }

        Text(
            text = "키보드가 끊기면 마우스가 넘어갈 목적지 채널",
            color = LogiColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )

        // Target channel chips: 1 / 2 / 3 / 순환
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val targets = listOf(
                0 to "1 ${channelNames.getOrElse(0) { "" }}".trim(),
                1 to "2 ${channelNames.getOrElse(1) { "" }}".trim(),
                2 to "3 ${channelNames.getOrElse(2) { "" }}".trim(),
                kr.logiswitch.data.AppPreferences.FOLLOW_TARGET_CYCLE to "순환"
            )
            for ((idx, label) in targets) {
                val selected = followTargetHostIndex == idx
                val isCurrentDevice = currentDeviceChannelIndex != null && idx == currentDeviceChannelIndex
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            when {
                                selected && isCurrentDevice -> LogiColors.Amber.copy(alpha = 0.16f)
                                selected -> LogiColors.Cyan.copy(alpha = 0.18f)
                                else -> LogiColors.Elevated
                            }
                        )
                        .border(
                            1.dp,
                            when {
                                selected && isCurrentDevice -> LogiColors.Amber
                                selected -> LogiColors.Cyan
                                else -> LogiColors.Border
                            },
                            RoundedCornerShape(10.dp)
                        )
                        .clickable { onSelectFollowTargetHost(idx) }
                        .padding(vertical = 7.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = label,
                        color = when {
                            selected && isCurrentDevice -> LogiColors.Amber
                            selected -> LogiColors.Cyan
                            else -> LogiColors.TextSecondary
                        },
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isCurrentDevice) {
                        Text(
                            text = "이 기기",
                            color = LogiColors.Mint,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        if (currentDeviceChannelIndex != null && followTargetHostIndex == currentDeviceChannelIndex) {
            Text(
                text = "⚠ 현재 기기와 같은 채널(${currentDeviceChannelIndex + 1}번)이라 제자리 전환됩니다 — 다른 채널이나 '순환'을 선택하세요",
                color = LogiColors.Amber,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        // Secondary action row: Keyboard picker + Test Follow Switch Now
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(LogiColors.Elevated)
                    .border(1.dp, LogiColors.Border, RoundedCornerShape(10.dp))
                    .clickable(onClick = onPickFollowKeyboard)
                    .padding(vertical = 9.dp, horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "키보드 선택",
                    color = LogiColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(LogiColors.Cyan.copy(alpha = 0.14f))
                    .border(1.dp, LogiColors.Cyan.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onTestFollowSwitch)
                    .padding(vertical = 9.dp, horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "전환 동작 지금 테스트",
                    color = LogiColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (!lastFollowStatus.isNullOrBlank()) {
            Text(
                text = "최근 감지: $lastFollowStatus",
                color = LogiColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        HorizontalDivider(color = LogiColors.Border, thickness = 1.dp)

        // Row 1.5: 한무무 자동 재연결 보조 (실험)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "한무무 자동 재연결 보조 (실험)",
                        color = LogiColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "이탈 3.5초 후 BLE 자동 대기 · 마우스 복귀 시 빠른 재연결 시도",
                        color = LogiColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
                Switch(
                    checked = keyboardAutoReconnectEnabled,
                    onCheckedChange = onToggleKeyboardAutoReconnect,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF061620),
                        checkedTrackColor = LogiColors.Cyan,
                        uncheckedThumbColor = LogiColors.TextSecondary,
                        uncheckedTrackColor = LogiColors.Elevated
                    )
                )
            }

            val reconnectBadgeColor = when {
                watchedKeyboardConnected || keyboardReconnectStatus.state == KeyboardReconnectState.CONNECTED -> LogiColors.Mint
                keyboardReconnectStatus.state == KeyboardReconnectState.ACTIVE_CONNECTING ||
                    keyboardReconnectStatus.state == KeyboardReconnectState.VERIFYING_HID ||
                    keyboardReconnectStatus.state == KeyboardReconnectState.PASSIVE_WAITING ||
                    keyboardReconnectStatus.state == KeyboardReconnectState.GRACE_WAIT -> LogiColors.Cyan
                keyboardReconnectStatus.state == KeyboardReconnectState.ACL_ONLY_NO_HID ||
                    keyboardReconnectStatus.state == KeyboardReconnectState.ERROR -> LogiColors.Amber
                else -> LogiColors.TextMuted
            }
            val reconnectBadgeLabel = if (watchedKeyboardConnected) {
                "● 연결됨"
            } else {
                keyboardReconnectStatus.state.badgeKo
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(reconnectBadgeColor.copy(alpha = 0.10f))
                        .border(1.dp, reconnectBadgeColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = reconnectBadgeLabel,
                        color = reconnectBadgeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(LogiColors.Elevated)
                        .border(1.dp, LogiColors.Cyan.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onTriggerKeyboardReconnectNow)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "지금 재연결 시도",
                        color = LogiColors.Cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (!keyboardReconnectStatus.lastResult.isNullOrBlank()) {
                Text(
                    text = "최근 재연결 결과: ${keyboardReconnectStatus.lastResult}",
                    color = LogiColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        HorizontalDivider(color = LogiColors.Border, thickness = 1.dp)

        // Row 2: 로지텍 키보드 동시 전환
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "로지텍 키보드 동시 전환",
                    color = LogiColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "마우스 전환 시 연결된 로지텍 키보드도 함께 이동 (HID++ 지원 시)",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = groupSwitchMode,
                onCheckedChange = onToggleGroupSwitchMode,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF061620),
                    checkedTrackColor = LogiColors.Cyan,
                    uncheckedThumbColor = LogiColors.TextSecondary,
                    uncheckedTrackColor = LogiColors.Elevated
                )
            )
        }
    }
}
