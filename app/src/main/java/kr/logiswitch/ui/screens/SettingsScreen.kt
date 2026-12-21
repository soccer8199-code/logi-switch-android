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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.logiswitch.data.InputEventEntry
import kr.logiswitch.data.LogiDeviceEntry
import kr.logiswitch.ui.theme.LogiColors
import kr.logiswitch.updater.ReleaseInfo

data class UpdateUiState(
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Int = 0,
    val updateAvailable: Boolean = false,
    val latestRelease: ReleaseInfo? = null,
    val statusMessage: String? = null
)

@Composable
fun SettingsScreen(
    versionName: String,
    versionCode: Int,
    updateState: UpdateUiState,
    channelNames: List<String>,
    otherPairedBluetooth: List<LogiDeviceEntry>,
    diagnosticLogs: List<String>,
    inputEvents: List<InputEventEntry>,
    lastCrashSummary: String?,
    bleDiagRunning: Boolean,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: (ReleaseInfo) -> Unit,
    onSaveChannelNames: (String, String, String) -> Unit,
    onRunBleDiagnostic: () -> Unit,
    onRunUsbDiagnostic: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onClearDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ch1 by remember(channelNames) { mutableStateOf(channelNames.getOrElse(0) { "채널 1" }) }
    var ch2 by remember(channelNames) { mutableStateOf(channelNames.getOrElse(1) { "채널 2" }) }
    var ch3 by remember(channelNames) { mutableStateOf(channelNames.getOrElse(2) { "채널 3" }) }
    var diagnosticsExpanded by remember { mutableStateOf(false) }
    var otherBtExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(LogiColors.Background),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "설정 · 진단",
                color = LogiColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp
            )
        }

        // 1. App Update Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(LogiColors.Card)
                    .border(
                        1.dp,
                        if (updateState.updateAvailable) LogiColors.Cyan.copy(alpha = 0.5f) else LogiColors.Border,
                        RoundedCornerShape(20.dp)
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = if (updateState.updateAvailable) LogiColors.Cyan else LogiColors.TextSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "앱 업데이트",
                            color = LogiColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "현재 버전 v$versionName · build $versionCode",
                            color = LogiColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    OutlinedButton(
                        onClick = onCheckUpdate,
                        enabled = !updateState.checking && !updateState.downloading,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (updateState.checking) "확인 중..." else "업데이트 확인",
                            color = LogiColors.Cyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (!updateState.statusMessage.isNullOrBlank()) {
                    Text(
                        text = updateState.statusMessage,
                        color = if (updateState.updateAvailable) LogiColors.Mint else LogiColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }

                val release = updateState.latestRelease
                if (updateState.updateAvailable && release != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(LogiColors.Elevated)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "새 버전 ${release.tagName} (build ${release.versionCode})",
                            color = LogiColors.Mint,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (release.releaseNotes.isNotBlank()) {
                            Text(
                                text = release.releaseNotes.take(400),
                                color = LogiColors.TextSecondary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }

                        if (updateState.downloading) {
                            LinearProgressIndicator(
                                progress = { updateState.downloadProgress / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = LogiColors.Cyan,
                                trackColor = LogiColors.Background
                            )
                            Text(
                                text = "다운로드 및 무결성 검증 중... ${updateState.downloadProgress}%",
                                color = LogiColors.Cyan,
                                fontSize = 12.sp
                            )
                        }

                        Button(
                            onClick = { onInstallUpdate(release) },
                            enabled = !updateState.downloading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = LogiColors.Cyan,
                                contentColor = Color(0xFF061620)
                            )
                        ) {
                            Text(
                                text = if (updateState.downloading) "다운로드 중..." else "지금 설치",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // 2. Channel Names Editor Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(LogiColors.Card)
                    .border(1.dp, LogiColors.Border, RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "채널 이름 편집",
                    color = LogiColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Easy-Switch 1·2·3번 버튼에 표시되는 기기 이름을 설정합니다",
                    color = LogiColors.TextSecondary,
                    fontSize = 12.sp
                )

                val tfColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = LogiColors.Cyan,
                    unfocusedBorderColor = LogiColors.Border,
                    focusedTextColor = LogiColors.TextPrimary,
                    unfocusedTextColor = LogiColors.TextPrimary,
                    focusedLabelColor = LogiColors.Cyan,
                    unfocusedLabelColor = LogiColors.TextSecondary
                )

                OutlinedTextField(
                    value = ch1,
                    onValueChange = { ch1 = it },
                    label = { Text("1번 채널 이름") },
                    singleLine = true,
                    colors = tfColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = ch2,
                    onValueChange = { ch2 = it },
                    label = { Text("2번 채널 이름") },
                    singleLine = true,
                    colors = tfColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = ch3,
                    onValueChange = { ch3 = it },
                    label = { Text("3번 채널 이름") },
                    singleLine = true,
                    colors = tfColors,
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = { onSaveChannelNames(ch1, ch2, ch3) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LogiColors.Elevated,
                        contentColor = LogiColors.Cyan
                    )
                ) {
                    Text(
                        text = "채널 이름 저장",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 3. Advanced Diagnostics Accordion (Collapsed by default)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(LogiColors.Card)
                    .border(1.dp, LogiColors.Border, RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { diagnosticsExpanded = !diagnosticsExpanded },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "고급 진단",
                            color = LogiColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "BLE GATT · USB-C Bolt · 실시간 버튼 코드 모니터",
                            color = LogiColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Icon(
                        imageVector = if (diagnosticsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = LogiColors.TextSecondary
                    )
                }

                AnimatedVisibility(visible = diagnosticsExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HorizontalDivider(color = LogiColors.Border)

                        if (!lastCrashSummary.isNullOrBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(LogiColors.Coral.copy(alpha = 0.12f))
                                    .border(1.dp, LogiColors.Coral.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "직전 비정상 종료 복구 기록",
                                    color = LogiColors.Coral,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = lastCrashSummary,
                                    color = LogiColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }

                        // Action buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onRunBleDiagnostic,
                                enabled = !bleDiagRunning,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 8.dp)
                            ) {
                                Text(
                                    if (bleDiagRunning) "BLE 진단 중..." else "BLE GATT 진단",
                                    fontSize = 12.sp,
                                    color = LogiColors.Cyan
                                )
                            }
                            OutlinedButton(
                                onClick = onRunUsbDiagnostic,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 8.dp)
                            ) {
                                Text("USB-C Bolt 진단", fontSize = 12.sp, color = LogiColors.Cyan)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onCopyDiagnostics,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LogiColors.Cyan,
                                    contentColor = Color(0xFF061620)
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("진단 결과 복사", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = onClearDiagnostics,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "지우기",
                                    tint = LogiColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        // Live Button Code Monitor
                        Text(
                            text = "실시간 버튼 코드 모니터",
                            color = LogiColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 76.dp, max = 140.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(LogiColors.Background)
                                .border(1.dp, LogiColors.Border, RoundedCornerShape(12.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        ) {
                            val monitorText = if (inputEvents.isEmpty()) {
                                "마우스 버튼이나 키보드를 누르면 여기에 코드가 표시됩니다."
                            } else {
                                inputEvents.take(25).joinToString("\n") { e ->
                                    "[${e.timestamp}][${e.kind}] ${e.codeLabel} · ${e.detail} · ${e.deviceName}"
                                }
                            }
                            Text(
                                text = monitorText,
                                color = LogiColors.Mint,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 16.sp
                            )
                        }

                        // Diagnostic Logs
                        Text(
                            text = "진단 로그",
                            color = LogiColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 90.dp, max = 180.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(LogiColors.Background)
                                .border(1.dp, LogiColors.Border, RoundedCornerShape(12.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        ) {
                            val logText = if (diagnosticLogs.isEmpty()) {
                                "기록된 진단 로그가 없습니다."
                            } else {
                                diagnosticLogs.takeLast(60).joinToString("\n")
                            }
                            Text(
                                text = logText,
                                color = LogiColors.TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 16.sp
                            )
                        }

                        // Optional non-input BT devices viewer
                        if (otherPairedBluetooth.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { otherBtExpanded = !otherBtExpanded }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "다른 블루투스 기기 보기 (${otherPairedBluetooth.size})",
                                    color = LogiColors.TextMuted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = if (otherBtExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = LogiColors.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            if (otherBtExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    otherPairedBluetooth.forEach { dev ->
                                        Text(
                                            text = "• ${dev.displayName} (${if (dev.connected) "연결됨" else "미연결"})",
                                            color = LogiColors.TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}
