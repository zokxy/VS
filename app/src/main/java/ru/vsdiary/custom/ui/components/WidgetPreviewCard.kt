package ru.vsdiary.custom.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.vsdiary.custom.data.ActiveLessonStatus
import ru.vsdiary.custom.data.ScheduleClock
import ru.vsdiary.custom.data.ThemeConfig

@Composable
fun WidgetPreviewCard(
    status: ActiveLessonStatus,
    theme: ThemeConfig,
    modifier: Modifier = Modifier
) {
    val accent = Color(theme.accentHex)
    val shape = RoundedCornerShape(theme.widgetCornerDp.dp)
    val displayLesson = status.currentLesson ?: status.todayLessons.getOrNull(3) ?: status.todayLessons.firstOrNull()
    val nextLesson = status.nextLesson ?: status.todayLessons.getOrNull(4)
    val minutesLeft = if (status.currentLesson != null) status.minutesLeft else 9
    val progress = if (status.currentLesson != null) (1f - status.progress).coerceIn(0.1f, 1f) else 0.72f

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.Black.copy(alpha = theme.widgetAlpha))
            .border(1.5.dp, Color(0xFF3A3A3E), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1.1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (theme.showRoomNumbers && displayLesson != null) {
                    Text(
                        text = "каб. ${displayLesson.room}  ",
                        color = Color(0xFF8E8E93),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Text(
                    text = "УРОК ${displayLesson?.number ?: 1}",
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.MenuBook,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = displayLesson?.shortName ?: "Отдых",
                    color = Color.White,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(46.dp)) {
                    Canvas(modifier = Modifier.size(44.dp)) {
                        drawArc(
                            color = Color(0xFF2C2C30),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = accent,
                            startAngle = -90f,
                            sweepAngle = 360f * progress,
                            useCenter = false,
                            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = minutesLeft.toString(),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "Далее:",
                        color = Color(0xFF8E8E93),
                        fontSize = 11.sp
                    )
                    val nxt = nextLesson?.let {
                        if (theme.showRoomNumbers) "${it.shortName} (${it.room})" else it.shortName
                    } ?: "Домой"
                    Text(
                        text = nxt,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(0.95f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            val highlightId = displayLesson?.id
            status.todayLessons.take(7).forEachIndexed { idx, item ->
                val isCurrent = item.id == highlightId
                val isPast = if (status.currentLesson != null) {
                    !isCurrent && ScheduleClock.isLessonPast(item)
                } else {
                    idx < 3
                }
                val color = when {
                    isCurrent -> accent
                    isPast -> Color(0xFF55555A)
                    else -> Color.White
                }
                val roomStr = if (theme.showRoomNumbers) " (${item.room})" else ""
                Text(
                    text = "${item.number}. ${item.shortName}$roomStr",
                    color = color,
                    fontSize = 12.sp,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
