package ru.vsdiary.custom.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.vsdiary.custom.data.HomeworkItem
import kotlin.math.roundToInt

private data class BubbleSlot(val xFrac: Float, val yDp: Int, val diameterDp: Int)

private val BUBBLE_LAYOUT = listOf(
    BubbleSlot(0.37f, 108, 126),
    BubbleSlot(0.24f, 6, 114),
    BubbleSlot(0.68f, 34, 118),
    BubbleSlot(0.02f, 44, 88),
    BubbleSlot(0.06f, 134, 96),
    BubbleSlot(0.66f, 152, 110),
    BubbleSlot(0.21f, 224, 108),
    BubbleSlot(0.50f, 244, 94),
    BubbleSlot(0.76f, 248, 86)
)

@Composable
fun HomeworkBubbleCluster(
    items: List<HomeworkItem>,
    accentColor: Color,
    isNothingStyle: Boolean,
    onSelect: (HomeworkItem) -> Unit
) {
    val active = items.filterNot { it.completed }.take(BUBBLE_LAYOUT.size)
    if (active.isEmpty()) return

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(355.dp)
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        active.forEachIndexed { index, hw ->
            val slot = BUBBLE_LAYOUT[index]
            val scale by animateFloatAsState(
                targetValue = if (hw.daysLeft == 0) 1.04f else 1f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                label = "bubbleScale"
            )
            val bubbleBg = when {
                isNothingStyle -> Color(0xFFFFFFFF)
                hw.daysLeft == 0 -> accentColor
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val textPrimary = when {
                isNothingStyle -> Color(0xFF000000)
                hw.daysLeft == 0 -> Color(0xFF000000)
                else -> MaterialTheme.colorScheme.onSurface
            }
            val textSecondary = when {
                isNothingStyle -> Color(0xFF5A5A60)
                hw.daysLeft == 0 -> Color(0xFF1A1A1A)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }

            Box(
                modifier = Modifier
                    .offset {
                        val maxX = (widthPx - slot.diameterDp.dp.toPx()).roundToInt().coerceAtLeast(0)
                        val xPx = (widthPx * slot.xFrac).roundToInt().coerceIn(0, maxX)
                        IntOffset(xPx, slot.yDp.dp.roundToPx())
                    }
                    .size(slot.diameterDp.dp)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(bubbleBg)
                    .border(
                        width = if (hw.daysLeft == 0) 2.5.dp else 1.dp,
                        color = if (hw.daysLeft == 0) accentColor else Color(0xFF2B2B2E),
                        shape = CircleShape
                    )
                    .clickable { onSelect(hw) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = hw.shortName,
                        color = textPrimary,
                        fontSize = if (slot.diameterDp >= 115) 18.sp else 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = hw.dueLabel,
                        color = textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
