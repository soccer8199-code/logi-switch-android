package kr.logiswitch.ui.screens

import android.view.KeyEvent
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
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.logiswitch.data.DefaultRemappableButtons
import kr.logiswitch.data.MappedAction
import kr.logiswitch.data.RemappableButtonSpec
import kr.logiswitch.engine.ReprogControlInfo
import kr.logiswitch.ui.components.InteractiveMxMasterDiagram
import kr.logiswitch.ui.theme.LogiColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ButtonsScreen(
    remapEnabled: Boolean,
    isAccessibilityEnabled: Boolean,
    isCapturingKey: Boolean,
    hidppLiveConnected: Boolean,
    activeDivertedCids: Set<Int>,
    discoveredControls: List<ReprogControlInfo>,
    channelNames: List<String>,
    buttonActions: Map<Int, MappedAction>,
    cidActions: Map<Int, MappedAction>,
    customKeyCodes: Set<Int>,
    knownCids: Set<Int>,
    onToggleRemapEnabled: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onSyncHidppNow: () -> Unit,
    onSelectButtonAction: (keyCode: Int, hidppCid: Int?, action: MappedAction) -> Unit,
    onSelectCidAction: (cid: Int, action: MappedAction) -> Unit,
    onStartCaptureKey: () -> Unit,
    onCancelCaptureKey: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Pair of (title, Triple(keyCodeOrNull, cidOrNull, currentAction))
    var editingTarget by remember { mutableStateOf<Triple<String, Int?, Int?>?>(null) }

    val primaryCodes = remember { DefaultRemappableButtons.primaryMouseButtons.map { it.keyCode }.toSet() }
    val primaryCids = remember { DefaultRemappableButtons.primaryMouseButtons.mapNotNull { it.hidppCid }.toSet() }

    val customSpecs = remember(customKeyCodes) {
        customKeyCodes
            .filter { !primaryCodes.contains(it) && it > 0 }
            .sorted()
            .map { code ->
                RemappableButtonSpec(
                    keyCode = code,
                    labelKo = "감지된 키 (${KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")})",
                    hint = "Android 키 매핑"
                )
            }
    }

    val discoveredDivertableCids = remember(discoveredControls) {
        discoveredControls.filter { it.isDivertable && !it.isProtectedPrimaryClick }.map { it.cid }.toSet()
    }
    val customCids = remember(knownCids, discoveredDivertableCids) {
        (knownCids + discoveredDivertableCids).filter { !primaryCids.contains(it) }.sorted()
    }

    // Merge primary keyCode & CID actions for the diagram badges
    val diagramActions = remember(buttonActions, cidActions) {
        DefaultRemappableButtons.primaryMouseButtons.associate { spec ->
            val act = spec.hidppCid?.let { cidActions[it] }?.takeIf { it != MappedAction.NONE }
                ?: buttonActions[spec.keyCode]
                ?: MappedAction.NONE
            spec.keyCode to act
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(LogiColors.Background),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "버튼 설정",
                        color = LogiColors.TextPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp
                    )
                    Text(
                        text = "마우스 도식이나 아래 목록에서 버튼을 눌러 지정하세요",
                        color = LogiColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = remapEnabled,
                    onCheckedChange = onToggleRemapEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF061620),
                        checkedTrackColor = LogiColors.Cyan,
                        uncheckedThumbColor = LogiColors.TextSecondary,
                        uncheckedTrackColor = LogiColors.Elevated
                    )
                )
            }
        }

        // Accessibility notice only when OFF
        if (!isAccessibilityEnabled) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(LogiColors.Elevated)
                        .border(1.dp, LogiColors.Amber.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onOpenAccessibilitySettings)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "버튼 매핑을 사용하려면 접근성에서 LogiSwitch를 켜주세요",
                        color = LogiColors.Amber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "켜기",
                        color = LogiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Interactive MX Master 4 Diagram
        item {
            InteractiveMxMasterDiagram(
                buttonActions = diagramActions,
                channelNames = channelNames,
                onSelectButton = { code, title ->
                    val preset = DefaultRemappableButtons.primaryMouseButtons.firstOrNull { it.keyCode == code }
                    editingTarget = Triple(title, code, preset?.hidppCid)
                }
            )
        }

        // Primary Mouse Buttons List + Honest Live HID++ Execution Status
        item {
            val hasAnyMappedCid = cidActions.values.any { it != MappedAction.NONE }
            val readyCount = activeDivertedCids.size
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MX Master 4 주요 버튼",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                when {
                    hidppLiveConnected && readyCount > 0 -> {
                        Text(
                            text = "● 실행 준비 완료 (HID++ ${readyCount}개 활성)",
                            color = LogiColors.Mint,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    hasAnyMappedCid -> {
                        Text(
                            text = "○ 매핑됨(연결 대기) · 지금 적용",
                            color = LogiColors.Amber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(onClick = onSyncHidppNow)
                        )
                    }
                    else -> {
                        Text(
                            text = "HID++ 대기 · Android 키",
                            color = LogiColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        items(DefaultRemappableButtons.primaryMouseButtons, key = { it.keyCode }) { spec ->
            val currentAction = spec.hidppCid?.let { cidActions[it] }?.takeIf { it != MappedAction.NONE }
                ?: buttonActions[spec.keyCode]
                ?: MappedAction.NONE
            val isDivertLive = spec.hidppCid != null && activeDivertedCids.contains(spec.hidppCid)
            val statusHint = when {
                currentAction != MappedAction.NONE && isDivertLive -> "● 실행 준비 완료 (HID++ 0x%04X 활성)".format(spec.hidppCid)
                currentAction != MappedAction.NONE && spec.hidppCid != null -> "○ 매핑됨 (HID++ 0x%04X 연결 대기)".format(spec.hidppCid)
                else -> spec.hint
            }
            ButtonMappingRow(
                title = spec.labelKo,
                subtitle = statusHint,
                actionLabel = currentAction.labelWithChannels(channelNames),
                isCustomized = currentAction != MappedAction.NONE,
                onClick = { editingTarget = Triple(spec.labelKo, spec.keyCode, spec.hidppCid) }
            )
        }

        // Custom Captured HID++ CID Buttons (e.g., MX Master 4 newly detected Gesture/Haptic CID)
        if (customCids.isNotEmpty()) {
            item {
                Text(
                    text = "감지된 HID++ 마우스 버튼 (0x1B04)",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }
            items(customCids, key = { "cid_$it" }) { cid ->
                val currentAction = cidActions[cid] ?: MappedAction.NONE
                val title = "${ReprogControlInfo.describeCidKo(cid)} (0x%04X)".format(cid)
                ButtonMappingRow(
                    title = title,
                    subtitle = "HID++ 직접 감지 (0x1B04 divert)",
                    actionLabel = currentAction.labelWithChannels(channelNames),
                    isCustomized = currentAction != MappedAction.NONE,
                    onClick = { editingTarget = Triple(title, null, cid) }
                )
            }
        }

        // Custom Captured Android Key Buttons
        if (customSpecs.isNotEmpty()) {
            item {
                Text(
                    text = "추가 감지된 Android 키",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }
            items(customSpecs, key = { it.keyCode }) { spec ->
                val currentAction = buttonActions[spec.keyCode] ?: MappedAction.NONE
                ButtonMappingRow(
                    title = spec.labelKo,
                    subtitle = spec.hint,
                    actionLabel = currentAction.labelWithChannels(channelNames),
                    isCustomized = currentAction != MappedAction.NONE,
                    onClick = { editingTarget = Triple(spec.labelKo, spec.keyCode, null) }
                )
            }
        }

        // 3-Way Auto-detect other button card
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (isCapturingKey) LogiColors.Cyan.copy(alpha = 0.16f) else LogiColors.Card)
                    .border(
                        1.dp,
                        if (isCapturingKey) LogiColors.Cyan else LogiColors.Border,
                        RoundedCornerShape(16.dp)
                    )
                    .clickable {
                        if (isCapturingKey) onCancelCaptureKey() else onStartCaptureKey()
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isCapturingKey) Icons.Rounded.TouchApp else Icons.Rounded.AddCircleOutline,
                    contentDescription = null,
                    tint = LogiColors.Cyan,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isCapturingKey) "3중 버튼 자동 감지 중..." else "기타 버튼 자동 감지",
                        color = LogiColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isCapturingKey) {
                            "마우스 제스처·사이드·휠 버튼을 지금 눌러주세요 (HID++ / Motion / Key 동시 감지 · 탭하면 취소)"
                        } else {
                            "앞뒤 위 제스처 키·Actions Ring·사이드 버튼을 눌러 자동 등록"
                        },
                        color = LogiColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }

    // ModalBottomSheet for 1-tap Korean action selection
    editingTarget?.let { (buttonTitle, keyCode, cid) ->
        val currentAction = cid?.let { cidActions[it] }?.takeIf { it != MappedAction.NONE }
            ?: keyCode?.let { buttonActions[it] }
            ?: MappedAction.NONE
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

        ModalBottomSheet(
            onDismissRequest = { editingTarget = null },
            sheetState = sheetState,
            containerColor = LogiColors.Card,
            contentColor = LogiColors.TextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = buttonTitle,
                    color = LogiColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (cid != null) "HID++ 직접 감지(0x%04X)로 실행할 동작을 선택하세요".format(cid)
                    else "이 버튼을 눌렀을 때 실행할 동작을 선택하세요",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(4.dp))

                MappedAction.primaryChoices.forEach { action ->
                    ActionSheetOption(
                        label = action.labelWithChannels(channelNames),
                        selected = currentAction == action,
                        onClick = {
                            if (keyCode != null) {
                                onSelectButtonAction(keyCode, cid, action)
                            } else if (cid != null) {
                                onSelectCidAction(cid, action)
                            }
                            editingTarget = null
                        }
                    )
                }

                HorizontalDivider(
                    color = LogiColors.Border,
                    modifier = Modifier.padding(vertical = 6.dp)
                )

                Text(
                    text = "안드로이드 동작",
                    color = LogiColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )

                MappedAction.systemChoices.forEach { action ->
                    ActionSheetOption(
                        label = action.labelKo,
                        selected = currentAction == action,
                        onClick = {
                            if (keyCode != null) {
                                onSelectButtonAction(keyCode, cid, action)
                            } else if (cid != null) {
                                onSelectCidAction(cid, action)
                            }
                            editingTarget = null
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ButtonMappingRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    isCustomized: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(LogiColors.Card)
            .border(
                1.dp,
                if (isCustomized) LogiColors.Mint.copy(alpha = 0.45f) else LogiColors.Border,
                RoundedCornerShape(16.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (isCustomized) LogiColors.Mint else LogiColors.TextMuted)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = LogiColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = LogiColors.TextMuted,
                fontSize = 11.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = actionLabel,
            color = if (isCustomized) LogiColors.Mint else LogiColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (isCustomized) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = LogiColors.TextMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ActionSheetOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) LogiColors.Cyan.copy(alpha = 0.16f) else LogiColors.Elevated)
            .border(
                1.dp,
                if (selected) LogiColors.Cyan else Color.Transparent,
                RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = if (selected) LogiColors.Cyan else LogiColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "선택됨",
                tint = LogiColors.Cyan,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
