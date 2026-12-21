package kr.logiswitch.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.logiswitch.data.MappedAction
import kr.logiswitch.ui.theme.LogiColors
import kotlin.math.roundToInt

/**
 * Compact Logi Options+ style MX Master 4 hero silhouette for the Devices tab.
 */
@Composable
fun MxMasterHeroIllustration(
    connected: Boolean,
    modifier: Modifier = Modifier
) {
    val accent = if (connected) LogiColors.Mint else LogiColors.TextMuted
    val bodyTop = if (connected) Color(0xFF343C4A) else Color(0xFF252A34)
    val bodyBottom = if (connected) Color(0xFF1F242E) else Color(0xFF181C23)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // Subtle ambient glow when connected
        if (connected) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(LogiColors.Cyan.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(w * 0.52f, h * 0.48f),
                    radius = w * 0.55f
                ),
                radius = w * 0.55f,
                center = Offset(w * 0.52f, h * 0.48f)
            )
        }

        // Ergonomic MX Master body silhouette (top-down sculpted contour with thumb wing)
        val bodyPath = Path().apply {
            moveTo(w * 0.34f, h * 0.10f)
            cubicTo(w * 0.50f, h * 0.04f, w * 0.72f, h * 0.08f, w * 0.78f, h * 0.26f)
            cubicTo(w * 0.84f, h * 0.46f, w * 0.83f, h * 0.74f, w * 0.70f, h * 0.88f)
            cubicTo(w * 0.58f, h * 0.96f, w * 0.36f, h * 0.94f, w * 0.27f, h * 0.80f)
            // Thumb wing bulge on left
            cubicTo(w * 0.16f, h * 0.70f, w * 0.14f, h * 0.54f, w * 0.22f, h * 0.42f)
            cubicTo(w * 0.24f, h * 0.28f, w * 0.26f, h * 0.15f, w * 0.34f, h * 0.10f)
            close()
        }

        drawPath(
            path = bodyPath,
            brush = Brush.verticalGradient(listOf(bodyTop, bodyBottom))
        )
        drawPath(
            path = bodyPath,
            color = if (connected) LogiColors.Cyan.copy(alpha = 0.55f) else LogiColors.Border,
            style = Stroke(width = 2.2f)
        )

        // Left / right button seam
        drawLine(
            color = Color(0xFF141820),
            start = Offset(w * 0.53f, h * 0.08f),
            end = Offset(w * 0.53f, h * 0.38f),
            strokeWidth = 2f
        )

        // MagSpeed metallic scroll wheel
        drawRoundRect(
            color = Color(0xFF566173),
            topLeft = Offset(w * 0.485f, h * 0.16f),
            size = Size(w * 0.09f, h * 0.19f),
            cornerRadius = CornerRadius(w * 0.045f, w * 0.045f)
        )

        // Thumb horizontal wheel accent
        drawRoundRect(
            color = Color(0xFF4A5568),
            topLeft = Offset(w * 0.23f, h * 0.40f),
            size = Size(w * 0.06f, h * 0.11f),
            cornerRadius = CornerRadius(4f, 4f)
        )

        // Status LED dot
        drawCircle(
            color = accent,
            radius = w * 0.032f,
            center = Offset(w * 0.53f, h * 0.43f)
        )
    }
}

private data class HotspotDef(
    val keyCode: Int,
    val title: String,
    val pinFractionX: Float,
    val pinFractionY: Float,
    val labelFractionX: Float,
    val labelFractionY: Float,
    val alignEnd: Boolean
)

private val MX_MASTER_HOTSPOTS = listOf(
    HotspotDef(
        keyCode = KeyEvent.KEYCODE_BUTTON_3,
        title = "가운데 휠 클릭",
        pinFractionX = 0.53f,
        pinFractionY = 0.27f,
        labelFractionX = 0.62f,
        labelFractionY = 0.10f,
        alignEnd = false
    ),
    HotspotDef(
        keyCode = KeyEvent.KEYCODE_FORWARD,
        title = "사이드 앞 버튼",
        pinFractionX = 0.35f,
        pinFractionY = 0.44f,
        labelFractionX = 0.02f,
        labelFractionY = 0.25f,
        alignEnd = false
    ),
    HotspotDef(
        keyCode = KeyEvent.KEYCODE_BACK,
        title = "사이드 뒤 버튼",
        pinFractionX = 0.34f,
        pinFractionY = 0.56f,
        labelFractionX = 0.02f,
        labelFractionY = 0.53f,
        alignEnd = false
    ),
    HotspotDef(
        keyCode = KeyEvent.KEYCODE_BUTTON_THUMBL,
        title = "엄지(제스처) 버튼",
        pinFractionX = 0.28f,
        pinFractionY = 0.70f,
        labelFractionX = 0.54f,
        labelFractionY = 0.78f,
        alignEnd = false
    )
)

/**
 * Interactive Logi Options+ style MX Master 4 diagram with clickable hotspot pins & action badges.
 */
@Composable
fun InteractiveMxMasterDiagram(
    buttonActions: Map<Int, MappedAction>,
    channelNames: List<String>,
    onSelectButton: (keyCode: Int, title: String) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(290.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(LogiColors.Card)
            .border(1.dp, LogiColors.Border, RoundedCornerShape(20.dp))
            .padding(12.dp)
    ) {
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()

        // Mouse body + leader lines + hotspot pins on Canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Soft cyan spotlight behind mouse
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(LogiColors.Cyan.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(w * 0.50f, h * 0.50f),
                    radius = h * 0.48f
                ),
                radius = h * 0.48f,
                center = Offset(w * 0.50f, h * 0.50f)
            )

            // Centered MX Master 4 body
            val cx = w * 0.50f
            val mouseW = h * 0.54f
            val mouseH = h * 0.80f
            val left = cx - mouseW / 2f
            val top = h * 0.10f

            val bodyPath = Path().apply {
                moveTo(left + mouseW * 0.34f, top + mouseH * 0.08f)
                cubicTo(
                    left + mouseW * 0.52f, top,
                    left + mouseW * 0.78f, top + mouseH * 0.06f,
                    left + mouseW * 0.85f, top + mouseH * 0.28f
                )
                cubicTo(
                    left + mouseW * 0.92f, top + mouseH * 0.54f,
                    left + mouseW * 0.88f, top + mouseH * 0.82f,
                    left + mouseW * 0.72f, top + mouseH * 0.94f
                )
                cubicTo(
                    left + mouseW * 0.56f, top + mouseH * 1.02f,
                    left + mouseW * 0.34f, top + mouseH * 0.96f,
                    left + mouseW * 0.24f, top + mouseH * 0.82f
                )
                // Thumb wing
                cubicTo(
                    left + mouseW * 0.08f, top + mouseH * 0.72f,
                    left + mouseW * 0.08f, top + mouseH * 0.54f,
                    left + mouseW * 0.18f, top + mouseH * 0.42f
                )
                cubicTo(
                    left + mouseW * 0.22f, top + mouseH * 0.26f,
                    left + mouseW * 0.24f, top + mouseH * 0.13f,
                    left + mouseW * 0.34f, top + mouseH * 0.08f
                )
                close()
            }

            drawPath(
                path = bodyPath,
                brush = Brush.verticalGradient(
                    listOf(Color(0xFF333B4A), Color(0xFF1D222C))
                )
            )
            drawPath(
                path = bodyPath,
                color = Color(0xFF475368),
                style = Stroke(width = 2.5f)
            )

            // Scroll wheel
            drawRoundRect(
                color = Color(0xFF616F85),
                topLeft = Offset(cx - mouseW * 0.04f, top + mouseH * 0.16f),
                size = Size(mouseW * 0.11f, mouseH * 0.20f),
                cornerRadius = CornerRadius(12f, 12f)
            )

            // Side buttons silhouette
            drawRoundRect(
                color = Color(0xFF4D596E),
                topLeft = Offset(left + mouseW * 0.20f, top + mouseH * 0.42f),
                size = Size(mouseW * 0.06f, mouseH * 0.09f),
                cornerRadius = CornerRadius(6f, 6f)
            )
            drawRoundRect(
                color = Color(0xFF4D596E),
                topLeft = Offset(left + mouseW * 0.19f, top + mouseH * 0.53f),
                size = Size(mouseW * 0.06f, mouseH * 0.09f),
                cornerRadius = CornerRadius(6f, 6f)
            )

            // Leader lines and glowing pins for each hotspot
            MX_MASTER_HOTSPOTS.forEach { spot ->
                val action = buttonActions[spot.keyCode] ?: MappedAction.NONE
                val customized = action != MappedAction.NONE
                val pinColor = if (customized) LogiColors.Mint else LogiColors.Cyan

                val pinPos = Offset(w * spot.pinFractionX, h * spot.pinFractionY)
                val targetX = if (spot.labelFractionX < 0.4f) w * (spot.labelFractionX + 0.26f) else w * (spot.labelFractionX + 0.04f)
                val targetY = h * (spot.labelFractionY + 0.06f)

                drawLine(
                    color = pinColor.copy(alpha = 0.55f),
                    start = pinPos,
                    end = Offset(targetX, targetY),
                    strokeWidth = 2.5f,
                    cap = StrokeCap.Round
                )

                // Outer ring
                drawCircle(
                    color = pinColor.copy(alpha = 0.26f),
                    radius = 15f,
                    center = pinPos
                )
                // Inner solid pin
                drawCircle(
                    color = pinColor,
                    radius = 7.5f,
                    center = pinPos
                )
                drawCircle(
                    color = LogiColors.Background,
                    radius = 3f,
                    center = pinPos
                )
            }
        }

        // Clickable floating callout pills for each hotspot
        MX_MASTER_HOTSPOTS.forEach { spot ->
            val action = buttonActions[spot.keyCode] ?: MappedAction.NONE
            val customized = action != MappedAction.NONE
            val borderColor = if (customized) LogiColors.Mint else LogiColors.Border
            val badgeColor = if (customized) LogiColors.Mint else LogiColors.TextSecondary

            val offsetX = (boxW * spot.labelFractionX).roundToInt()
            val offsetY = (boxH * spot.labelFractionY).roundToInt()

            Column(
                modifier = Modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .clip(RoundedCornerShape(12.dp))
                    .background(LogiColors.Elevated.copy(alpha = 0.96f))
                    .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                    .clickable { onSelectButton(spot.keyCode, spot.title) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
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
