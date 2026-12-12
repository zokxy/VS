package ru.vsdiary.custom.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.runBlocking
import ru.vsdiary.custom.MainActivity
import ru.vsdiary.custom.data.ActiveLessonStatus
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.DiaryState
import ru.vsdiary.custom.data.ScheduleClock

class ScheduleWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repo = DiaryRepository(context)
        val state = repo.getState()
        val status = ScheduleClock.evaluate(state.lessons)

        provideContent {
            SplitScheduleWidgetContent(state = state, status = status)
        }
    }
}

@Composable
private fun SplitScheduleWidgetContent(
    state: DiaryState,
    status: ActiveLessonStatus
) {
    val theme = state.theme
    val accent = Color(theme.accentHex)
    val bgColor = Color(0xFF000000).copy(alpha = theme.widgetAlpha.coerceIn(0.45f, 1f))
    val muted = Color(0xFF6E6E73)
    val dimPast = Color(0xFF4A4A4E)
    val white = Color(0xFFFFFFFF)

    val displayLesson = status.currentLesson ?: status.todayLessons.firstOrNull()
    val ringText = if (status.currentLesson != null) status.minutesLeft.toString() else "—"
    val ringBmp = RingBitmapRenderer.createProgressRing(
        minutesText = ringText,
        progress = if (status.currentLesson != null) (1f - status.progress).coerceIn(0.08f, 1f) else 0.08f,
        accentColor = accent.toArgb()
    )

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(bgColor)
            .cornerRadius(theme.widgetCornerDp.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = GlanceModifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (theme.showRoomNumbers && displayLesson != null) {
                        Text(
                            text = "каб. ${displayLesson.room}  ",
                            style = TextStyle(
                                color = ColorProvider(muted),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1
                        )
                    }
                    Text(
                        text = if (status.currentLesson != null) {
                            if (status.isBreak) "СКОРО ${status.currentLesson.number}" else "УРОК ${status.currentLesson.number}"
                        } else {
                            "ОКОНЧЕНЫ"
                        },
                        style = TextStyle(
                            color = ColorProvider(accent),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                }

                Spacer(GlanceModifier.height(4.dp))

                Text(
                    text = displayLesson?.shortName ?: "Отдых",
                    style = TextStyle(
                        color = ColorProvider(white),
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )

                Spacer(GlanceModifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        provider = ImageProvider(ringBmp),
                        contentDescription = "Timer",
                        modifier = GlanceModifier.size(44.dp)
                    )
                    Spacer(GlanceModifier.width(8.dp))
                    Column {
                        Text(
                            text = "Далее:",
                            style = TextStyle(
                                color = ColorProvider(muted),
                                fontSize = 10.sp
                            ),
                            maxLines = 1
                        )
                        val nextLabel = status.nextLesson?.let { next ->
                            if (theme.showRoomNumbers) "${next.shortName} (${next.room})" else next.shortName
                        } ?: "Домой"
                        Text(
                            text = nextLabel,
                            style = TextStyle(
                                color = ColorProvider(white),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    }
                }
            }

            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .padding(start = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                status.todayLessons.take(7).forEach { item ->
                    val isCurrent = status.currentLesson?.id == item.id
                    val isPast = !isCurrent && ScheduleClock.isLessonPast(item)
                    val textColor = when {
                        isCurrent -> accent
                        isPast -> dimPast
                        else -> white
                    }
                    val roomSuffix = if (theme.showRoomNumbers) " (${item.room})" else ""
                    Text(
                        text = "${item.number}. ${item.shortName}$roomSuffix",
                        style = TextStyle(
                            color = ColorProvider(textColor),
                            fontSize = 11.sp,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.height(1.dp))
                }
            }
        }
    }
}

class ScheduleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScheduleWidget()
}

object ScheduleWidgetUpdater {
    suspend fun updateAllWidgets(context: Context) {
        runCatching {
            ScheduleWidget().updateAll(context)
        }
    }

    fun updateBlocking(context: Context) {
        runBlocking { updateAllWidgets(context) }
    }
}
