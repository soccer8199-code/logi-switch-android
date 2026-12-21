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
import kr.logiswitch.ui.components.InteractiveMxMasterDiagram
import kr.logiswitch.ui.theme.LogiColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ButtonsScreen(
    remapEnabled: Boolean,
    isAccessibilityEnabled: Boolean,
    isCapturingKey: Boolean,
    channelNames: List<String>,
    buttonActions: Map<Int, MappedAction>,
    customKeyCodes: Set<Int>,
    onToggleRemapEnabled: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onSelectButtonAction: (keyCode: Int, action: MappedAction) -> Unit,
    onStartCaptureKey: () -> Unit,
    onCancelCaptureKey: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingButton by remember { mutableStateOf<Pair<Int, String>?>(null) }

    val primaryCodes = remember { DefaultRemappableButtons.primaryMouseButtons.map { it.keyCode }.toSet() }
    val customSpecs = remember(customKeyCodes) {
        customKeyCodes
            .filter { !primaryCodes.contains(it) }
            .sorted()
            .map { code ->
                RemappableButtonSpec(
                    keyCode = code,
                    labelKo = "감지된 버튼 (${KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")})",
                    hint = "사용자 추가 버튼"
                )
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
                buttonActions = buttonActions,
                channelNames = channelNames,
                onSelectButton = { code, title -> editingButton = code to title }
            )
        }

        // Primary Mouse Buttons List
        item {
            Text(
                text = "주요 버튼",
                color = LogiColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 4.dp)
            )
        }

        items(DefaultRemappableButtons.primaryMouseButtons, key = { it.keyCode }) { spec ->
            val currentAction = buttonActions[spec.keyCode] ?: MappedAction.NONE
            ButtonMappingRow(
                title = spec.labelKo,
                subtitle = spec.hint,
                actionLabel = currentAction.labelWithChannels(channelNames),
                isCustomized = currentAction != MappedAction.NONE,
                onClick = { editingButton = spec.keyCode to spec.labelKo }
            )
        }

        // Custom Captured Buttons
        if (customSpecs.isNotEmpty()) {
            item {
                Text(
                    text = "추가 감지된 버튼",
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
                    onClick = { editingButton = spec.keyCode to spec.labelKo }
                )
            }
        }

        // Auto-detect other button card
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
                        text = if (isCapturingKey) "버튼 입력 대기 중..." else "기타 버튼 자동 감지",
                        color = LogiColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isCapturingKey) {
                            "추가할 마우스 버튼을 지금 한 번 눌러주세요 (다시 누르면 취소)"
                        } else {
                            "목록에 없는 마우스/키보드 버튼을 눌러 바로 추가"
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
    editingButton?.let { (keyCode, buttonTitle) ->
        val currentAction = buttonActions[keyCode] ?: MappedAction.NONE
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

        ModalBottomSheet(
            onDismissRequest = { editingButton = null },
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
                    text = "이 버튼을 눌렀을 때 실행할 동작을 선택하세요",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(4.dp))

                MappedAction.primaryChoices.forEach { action ->
                    ActionSheetOption(
                        label = action.labelWithChannels(channelNames),
                        selected = currentAction == action,
                        onClick = {
                            onSelectButtonAction(keyCode, action)
                            editingButton = null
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
                            onSelectButtonAction(keyCode, action)
                            editingButton = null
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
