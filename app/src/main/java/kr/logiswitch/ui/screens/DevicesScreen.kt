package kr.logiswitch.ui.screens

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
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.data.TransportKind
import kr.logiswitch.ui.components.MxMasterHeroIllustration
import kr.logiswitch.ui.theme.LogiColors

@Composable
fun DevicesScreen(
    snapshot: DeviceDiscoverySnapshot,
    channelNames: List<String>,
    activeHostIndex: Int,
    switchingHostIndex: Int?,
    lastSwitchMessage: String?,
    hasBtPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    updateAvailable: Boolean,
    followKeyboardEnabled: Boolean,
    followKeyboardName: String,
    followTargetHostIndex: Int,
    groupSwitchMode: Boolean,
    onRefreshDevices: () -> Unit,
    onUpdateIconClick: () -> Unit,
    onRequestBtPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onSwitchHost: (Int) -> Unit,
    onToggleFollowKeyboard: (Boolean) -> Unit,
    onPickFollowKeyboard: () -> Unit,
    onSelectFollowTargetHost: (Int) -> Unit,
    onToggleGroupSwitchMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    // Identify primary Logitech hero device (prefer connected Logitech mouse/USB, then any connected mouse, then paired Logitech)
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

        // 3. Empty live-connection notice when zero mice/keyboards are currently connected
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
                            text = "현재 연결된 마우스·키보드가 없습니다. 기기를 연결하면 자동으로 표시됩니다.",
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
                activeHostIndex = activeHostIndex,
                switchingHostIndex = switchingHostIndex,
                lastSwitchMessage = lastSwitchMessage,
                onSwitchHost = onSwitchHost
            )
        }

        // 5. Other Currently Connected Mice / Keyboards (bright active cards)
        if (otherConnectedPeripherals.isNotEmpty()) {
            item {
                Text(
                    text = "지금 연결된 기기",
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

        // 6. Keyboard Sync Card (1-line toggles)
        item {
            KeyboardSyncCard(
                channelNames = channelNames,
                followKeyboardEnabled = followKeyboardEnabled,
                followKeyboardName = followKeyboardName,
                followTargetHostIndex = followTargetHostIndex,
                groupSwitchMode = groupSwitchMode,
                onToggleFollowKeyboard = onToggleFollowKeyboard,
                onPickFollowKeyboard = onPickFollowKeyboard,
                onSelectFollowTargetHost = onSelectFollowTargetHost,
                onToggleGroupSwitchMode = onToggleGroupSwitchMode
            )
        }

        // 7. Disconnected Paired Input Devices (muted section)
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
    activeHostIndex: Int,
    switchingHostIndex: Int?,
    lastSwitchMessage: String?,
    onSwitchHost: (Int) -> Unit
) {
    val deviceTitle = heroDevice?.displayName ?: "MX Master 4"
    val statusText = when {
        connected && heroDevice?.transportKind == TransportKind.USB_RECEIVER -> "연결됨 (USB-C Bolt)"
        connected && heroDevice?.transportKind == TransportKind.BLE -> "연결됨 (Bluetooth)"
        connected -> "연결됨"
        else -> "미연결"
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
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero header row: Illustration + Name + Connection Status Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MxMasterHeroIllustration(
                connected = connected,
                modifier = Modifier.size(width = 74.dp, height = 84.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = deviceTitle,
                    color = LogiColors.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (connected) LogiColors.Mint.copy(alpha = 0.14f)
                            else LogiColors.Elevated
                        )
                        .padding(horizontal = 10.dp, vertical = 5.dp),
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
                        text = statusText,
                        color = if (connected) LogiColors.Mint else LogiColors.TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Easy-Switch 1 · 2 · 3 Big Channel Buttons
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Easy-Switch 기기 전환",
                color = LogiColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (index in 0..2) {
                    val isSelected = activeHostIndex == index
                    val isBusy = switchingHostIndex == index
                    val alias = channelNames.getOrElse(index) { "${index + 1}번" }

                    val bg = if (isSelected) LogiColors.Cyan.copy(alpha = 0.16f) else LogiColors.Elevated
                    val border = if (isSelected) LogiColors.Cyan else LogiColors.Border

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(bg)
                            .border(if (isSelected) 1.5.dp else 1.dp, border, RoundedCornerShape(16.dp))
                            .clickable(enabled = switchingHostIndex == null) { onSwitchHost(index) }
                            .padding(vertical = 14.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) LogiColors.Cyan else LogiColors.Card),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = if (isSelected) LogiColors.Background else LogiColors.Cyan
                                )
                            } else {
                                Text(
                                    text = "${index + 1}",
                                    color = if (isSelected) Color(0xFF061620) else LogiColors.TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Text(
                            text = alias,
                            color = if (isSelected) LogiColors.TextPrimary else LogiColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        if (!lastSwitchMessage.isNullOrBlank()) {
            Text(
                text = lastSwitchMessage,
                color = LogiColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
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
        DeviceRole.KEYBOARD -> Icons.Rounded.Keyboard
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.58f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (dimmed) LogiColors.Card else LogiColors.Elevated)
            .border(
                width = 1.dp,
                color = if (device.connected) LogiColors.Mint.copy(alpha = 0.35f) else LogiColors.Border,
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
                tint = if (device.connected) LogiColors.Cyan else LogiColors.TextMuted,
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.displayName,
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
                    color = if (device.connected) LogiColors.Mint else LogiColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun KeyboardSyncCard(
    channelNames: List<String>,
    followKeyboardEnabled: Boolean,
    followKeyboardName: String,
    followTargetHostIndex: Int,
    groupSwitchMode: Boolean,
    onToggleFollowKeyboard: (Boolean) -> Unit,
    onPickFollowKeyboard: () -> Unit,
    onSelectFollowTargetHost: (Int) -> Unit,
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
                Text(
                    text = if (followKeyboardEnabled) {
                        "감시 중: $followKeyboardName"
                    } else {
                        "키보드가 다른 기기로 넘어가면 마우스도 따라 전환"
                    },
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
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

        // Compact target channel chips (1 / 2 / 3) + keyboard selector chip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (idx in 0..2) {
                val selected = followTargetHostIndex == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) LogiColors.Cyan.copy(alpha = 0.18f) else LogiColors.Elevated)
                        .border(
                            1.dp,
                            if (selected) LogiColors.Cyan else LogiColors.Border,
                            RoundedCornerShape(10.dp)
                        )
                        .clickable { onSelectFollowTargetHost(idx) }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${idx + 1} ${channelNames.getOrElse(idx) { "" }}",
                        color = if (selected) LogiColors.Cyan else LogiColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(LogiColors.Elevated)
                    .border(1.dp, LogiColors.Border, RoundedCornerShape(10.dp))
                    .clickable(onClick = onPickFollowKeyboard)
                    .padding(vertical = 8.dp, horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "키보드 선택",
                    color = LogiColors.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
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
                    text = "마우스 전환 시 연결된 로지텍 키보드도 함께 이동",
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
