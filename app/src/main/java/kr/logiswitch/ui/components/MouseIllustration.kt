package kr.logiswitch.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.logiswitch.data.MappedAction
import kr.logiswitch.ui.theme.LogiColors
import kotlin.math.roundToInt

/**
 * Shared MX Master 4 vector silhouette drawn inside an explicit bounding box (left, top, width, height)
 * so both hero illustrations and interactive hotspot pins share one exact coordinate system.
 */
private fun DrawScope.drawMxMaster4Body(
    left: Float,
    top: Float,
    w: Float,
    h: Float,
    connected: Boolean,
    showDetailButtons: Boolean
) {
    val bodyTop = if (connected) Color(0xFF363E4D) else Color(0xFF262C36)
    val bodyBottom = if (connected) Color(0xFF1D222C) else Color(0xFF171B22)
    val strokeColor = if (connected) LogiColors.Cyan.copy(alpha = 0.55f) else Color(0xFF475368)

    // Sculpted ergonomic MX Master 4 body contour (with left thumb rest wing)
    val bodyPath = Path().apply {
        moveTo(left + w * 0.36f, top + h * 0.05f)
        // Front right slope
        cubicTo(
            left + w * 0.54f, top + h * 0.00f,
            left + w * 0.80f, top + h * 0.04f,
            left + w * 0.88f, top + h * 0.24f
        )
        // Right side palm curve
        cubicTo(
            left + w * 0.95f, top + h * 0.50f,
            left + w * 0.92f, top + h * 0.78f,
            left + w * 0.76f, top + h * 0.92f
        )
        // Rear heel curve
        cubicTo(
            left + w * 0.60f, top + h * 1.01f,
            left + w * 0.34f, top + h * 0.96f,
            left + w * 0.24f, top + h * 0.80f
        )
        // Prominent ergonomic thumb wing on left
        cubicTo(
            left + w * 0.06f, top + h * 0.72f,
            left + w * 0.05f, top + h * 0.54f,
            left + w * 0.16f, top + h * 0.41f
        )
        // Left front button edge
        cubicTo(
            left + w * 0.21f, top + h * 0.26f,
            left + w * 0.24f, top + h * 0.11f,
            left + w * 0.36f, top + h * 0.05f
        )
        close()
    }

    drawPath(
        path = bodyPath,
        brush = Brush.verticalGradient(
            colors = listOf(bodyTop, bodyBottom),
            startY = top,
            endY = top + h
        )
    )
    drawPath(
        path = bodyPath,
        color = strokeColor,
        style = Stroke(width = 2.4f)
    )

    // Left / right primary button seam
    drawLine(
        color = Color(0xFF12161E),
        start = Offset(left + w * 0.55f, top + h * 0.02f),
        end = Offset(left + w * 0.55f, top + h * 0.38f),
        strokeWidth = 2f
    )

    // MagSpeed metallic scroll wheel
    drawRoundRect(
        color = Color(0xFF637188),
        topLeft = Offset(left + w * 0.495f, top + h * 0.14f),
        size = Size(w * 0.11f, h * 0.20f),
        cornerRadius = CornerRadius(w * 0.055f, w * 0.055f)
    )

    // Mode shift button below scroll wheel
    drawRoundRect(
        color = Color(0xFF444E61),
        topLeft = Offset(left + w * 0.515f, top + h * 0.37f),
        size = Size(w * 0.07f, h * 0.055f),
        cornerRadius = CornerRadius(4f, 4f)
    )

    // Thumb horizontal scroll wheel
    drawRoundRect(
        color = Color(0xFF536076),
        topLeft = Offset(left + w * 0.20f, top + h * 0.33f),
        size = Size(w * 0.075f, h * 0.10f),
        cornerRadius = CornerRadius(5f, 5f)
    )

    if (showDetailButtons) {
        // MX Master 4 dedicated Gesture button above Forward/Back side buttons
        drawRoundRect(
            color = Color(0xFF6B7B96),
            topLeft = Offset(left + w * 0.20f, top + h * 0.35f),
            size = Size(w * 0.08f, h * 0.065f),
            cornerRadius = CornerRadius(5f, 5f)
        )
        // Side Forward button (upper)
        drawRoundRect(
            color = Color(0xFF5A6880),
            topLeft = Offset(left + w * 0.18f, top + h * 0.45f),
            size = Size(w * 0.075f, h * 0.085f),
            cornerRadius = CornerRadius(5f, 5f)
        )
        // Side Back button (lower)
        drawRoundRect(
            color = Color(0xFF5A6880),
            topLeft = Offset(left + w * 0.17f, top + h * 0.555f),
            size = Size(w * 0.075f, h * 0.085f),
            cornerRadius = CornerRadius(5f, 5f)
        )
        // MX Master 4 Thumb Haptic Sense Panel / Actions Ring
        drawRoundRect(
            color = Color(0xFF455064),
            topLeft = Offset(left + w * 0.11f, top + h * 0.675f),
            size = Size(w * 0.12f, h * 0.085f),
            cornerRadius = CornerRadius(8f, 8f)
        )
    }

    // Status LED
    drawCircle(
        color = if (connected) LogiColors.Mint else LogiColors.TextMuted,
        radius = w * 0.03f,
        center = Offset(left + w * 0.55f, top + h * 0.46f)
    )
}

/**
 * Compact Logi Options+ style MX Master 4 hero silhouette for the Devices tab.
 */
@Composable
fun MxMasterHeroIllustration(
    connected: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (connected) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(LogiColors.Cyan.copy(alpha = 0.20f), Color.Transparent),
                    center = Offset(w * 0.52f, h * 0.50f),
                    radius = maxOf(w, h) * 0.52f
                ),
                radius = maxOf(w, h) * 0.52f,
                center = Offset(w * 0.52f, h * 0.50f)
            )
        }
        val mouseH = h * 0.88f
        val mouseW = minOf(w * 0.86f, mouseH * 0.68f)
        val left = (w - mouseW) / 2f
        val top = (h - mouseH) / 2f
        drawMxMaster4Body(
            left = left,
            top = top,
            w = mouseW,
            h = mouseH,
            connected = connected,
            showDetailButtons = false
        )
    }
}

private data class MouseHotspotDef(
    val keyCode: Int,
    val title: String,
    /** Normalized X/Y inside the MX Master 4 mouse bounding box (0f..1f) */
    val mouseRelX: Float,
    val mouseRelY: Float,
    /** Whether the callout pill sits on the left or right side of the mouse */
    val onRightSide: Boolean,
    /** Normalized vertical center of the callout pill inside the stage (0f..1f) */
    val pillCenterRelY: Float
)

private val MX_MASTER_HOTSPOTS = listOf(
    MouseHotspotDef(
        keyCode = kr.logiswitch.data.DefaultRemappableButtons.VIRTUAL_KEYCODE_TOP_GESTURE,
        title = "제스처 (앞·뒤 위)",
        mouseRelX = 0.24f,
        mouseRelY = 0.38f,
        onRightSide = false,
        pillCenterRelY = 0.18f
    ),
    MouseHotspotDef(
        keyCode = KeyEvent.KEYCODE_FORWARD,
        title = "사이드 앞 버튼",
        mouseRelX = 0.215f,
        mouseRelY = 0.49f,
        onRightSide = false,
        pillCenterRelY = 0.50f
    ),
    MouseHotspotDef(
        keyCode = KeyEvent.KEYCODE_BACK,
        title = "사이드 뒤 버튼",
        mouseRelX = 0.205f,
        mouseRelY = 0.60f,
        onRightSide = false,
        pillCenterRelY = 0.82f
    ),
    MouseHotspotDef(
        keyCode = KeyEvent.KEYCODE_BUTTON_3,
        title = "가운데 휠 클릭",
        mouseRelX = 0.55f,
        mouseRelY = 0.24f,
        onRightSide = true,
        pillCenterRelY = 0.26f
    ),
    MouseHotspotDef(
        keyCode = KeyEvent.KEYCODE_BUTTON_THUMBL,
        title = "엄지 패널(Ring)",
        mouseRelX = 0.175f,
        mouseRelY = 0.72f,
        onRightSide = true,
        pillCenterRelY = 0.72f
    )
)

/**
 * Interactive Logi Options+ style MX Master 4 diagram.
 * Mouse silhouette, pointer leader lines, pin dots, and touch targets all use ONE unified coordinate
 * system anchored to the mouse bounding box, ensuring identical alignment on both portrait phones
 * and landscape tablets (Galaxy Tab S9 Ultra).
 */
@Composable
fun InteractiveMxMasterDiagram(
    buttonActions: Map<Int, MappedAction>,
    channelNames: List<String>,
    onSelectButton: (keyCode: Int, title: String) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(LogiColors.Card)
            .border(1.dp, LogiColors.Border, RoundedCornerShape(20.dp))
            .padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        // Fixed max-width centered stage prevents wide tablet landscape screens from stretching pills away from the mouse
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .height(280.dp)
        ) {
            val density = LocalDensity.current
            val stageW = constraints.maxWidth.toFloat()
            val stageH = constraints.maxHeight.toFloat()

            // Unified mouse bounding box inside the stage
            val mouseH = stageH * 0.84f
            val mouseW = minOf(mouseH * 0.64f, stageW * 0.34f)
            val mouseLeft = (stageW - mouseW) / 2f
            val mouseTop = (stageH - mouseH) / 2f
            val mouseRight = mouseLeft + mouseW

            // Callout pill geometry derived from the exact remaining side margins
            val sideGapPx = with(density) { 10.dp.toPx() }
            val availableSideW = ((stageW - mouseW) / 2f - sideGapPx).coerceAtLeast(with(density) { 86.dp.toPx() })
            val pillWidthPx = minOf(availableSideW, with(density) { 136.dp.toPx() })
            val pillHeightPx = with(density) { 48.dp.toPx() }
            val pillWidthDp = with(density) { pillWidthPx.toDp() }
            val pinTouchSizePx = with(density) { 40.dp.toPx() }

            Canvas(modifier = Modifier.fillMaxSize()) {
                // Soft ambient spotlight centered on mouse
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(LogiColors.Cyan.copy(alpha = 0.13f), Color.Transparent),
                        center = Offset(mouseLeft + mouseW / 2f, mouseTop + mouseH / 2f),
                        radius = mouseH * 0.56f
                    ),
                    radius = mouseH * 0.56f,
                    center = Offset(mouseLeft + mouseW / 2f, mouseTop + mouseH / 2f)
                )

                // Draw MX Master 4 body in the exact mouse bounding box
                drawMxMaster4Body(
                    left = mouseLeft,
                    top = mouseTop,
                    w = mouseW,
                    h = mouseH,
                    connected = true,
                    showDetailButtons = true
                )

                // Draw leader lines & glowing pins in the exact same coordinate space
                MX_MASTER_HOTSPOTS.forEach { spot ->
                    val action = buttonActions[spot.keyCode] ?: MappedAction.NONE
                    val customized = action != MappedAction.NONE
                    val pinColor = if (customized) LogiColors.Mint else LogiColors.Cyan

                    val pinX = mouseLeft + mouseW * spot.mouseRelX
                    val pinY = mouseTop + mouseH * spot.mouseRelY

                    val pillCenterY = (stageH * spot.pillCenterRelY)
                        .coerceIn(pillHeightPx / 2f, stageH - pillHeightPx / 2f)
                    val anchorX = if (spot.onRightSide) {
                        (mouseRight + sideGapPx).coerceAtMost(stageW - pillWidthPx)
                    } else {
                        (mouseLeft - sideGapPx).coerceAtLeast(pillWidthPx)
                    }

                    // Clean 2-segment elbow leader line from pin to pill edge
                    val elbowX = if (spot.onRightSide) {
                        anchorX - sideGapPx * 0.45f
                    } else {
                        anchorX + sideGapPx * 0.45f
                    }
                    val leaderPath = Path().apply {
                        moveTo(pinX, pinY)
                        lineTo(elbowX, pillCenterY)
                        lineTo(anchorX, pillCenterY)
                    }
                    drawPath(
                        path = leaderPath,
                        color = pinColor.copy(alpha = 0.65f),
                        style = Stroke(width = 2.4f, cap = StrokeCap.Round)
                    )

                    // Outer glow ring + solid pin
                    drawCircle(
                        color = pinColor.copy(alpha = 0.25f),
                        radius = 14f,
                        center = Offset(pinX, pinY)
                    )
                    drawCircle(
                        color = pinColor,
                        radius = 7f,
                        center = Offset(pinX, pinY)
                    )
                    drawCircle(
                        color = LogiColors.Background,
                        radius = 2.8f,
                        center = Offset(pinX, pinY)
                    )
                }
            }

            // Clickable touch targets directly on each pin AND on each callout pill
            MX_MASTER_HOTSPOTS.forEach { spot ->
                val action = buttonActions[spot.keyCode] ?: MappedAction.NONE
                val customized = action != MappedAction.NONE
                val borderColor = if (customized) LogiColors.Mint else LogiColors.Border
                val badgeColor = if (customized) LogiColors.Mint else LogiColors.TextSecondary

                val pinX = mouseLeft + mouseW * spot.mouseRelX
                val pinY = mouseTop + mouseH * spot.mouseRelY

                // Direct pin tap target (40dp centered on pin)
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (pinX - pinTouchSizePx / 2f).roundToInt(),
                                (pinY - pinTouchSizePx / 2f).roundToInt()
                            )
                        }
                        .size(40.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSelectButton(spot.keyCode, spot.title) }
                )

                // Callout pill positioned symmetrically on left or right of mouseRect
                val pillLeft = if (spot.onRightSide) {
                    (mouseRight + sideGapPx).coerceAtMost(stageW - pillWidthPx)
                } else {
                    (mouseLeft - sideGapPx - pillWidthPx).coerceAtLeast(0f)
                }
                val pillTop = (stageH * spot.pillCenterRelY - pillHeightPx / 2f)
                    .coerceIn(0f, stageH - pillHeightPx)

                Column(
                    modifier = Modifier
                        .offset { IntOffset(pillLeft.roundToInt(), pillTop.roundToInt()) }
                        .width(pillWidthDp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(LogiColors.Elevated.copy(alpha = 0.96f))
                        .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                        .clickable { onSelectButton(spot.keyCode, spot.title) }
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = spot.title,
                        color = LogiColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = action.shortBadgeWithChannels(channelNames),
                        color = badgeColor,
                        fontSize = 10.sp,
                        fontWeight = if (customized) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
