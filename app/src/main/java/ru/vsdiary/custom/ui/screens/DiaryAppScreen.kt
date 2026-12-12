package ru.vsdiary.custom.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ru.vsdiary.custom.data.AppStyle
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.DiaryState
import ru.vsdiary.custom.data.HomeworkItem
import ru.vsdiary.custom.data.ScheduleClock
import ru.vsdiary.custom.data.SubjectMarks
import ru.vsdiary.custom.sync.DirectApiSync
import ru.vsdiary.custom.sync.SyncResult
import ru.vsdiary.custom.ui.components.DotMatrixClock
import ru.vsdiary.custom.ui.components.HomeworkBubbleCluster
import ru.vsdiary.custom.ui.components.WidgetPreviewCard
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

private enum class MainTab(val title: String) {
    WALL("Стена"),
    HW("ДЗ"),
    LESSONS("Уроки"),
    MARKS("Оценки")
}

private val ACCENT_PRESETS = listOf(
    0xFFFF2E5B to "Crimson",
    0xFF00E5FF to "Cyan",
    0xFFC6FF00 to "Acid",
    0xFF9D4EDD to "Violet",
    0xFFFF6B00 to "Orange",
    0xFFFFFFFF to "Mono"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiaryAppScreen(
    state: DiaryState,
    repo: DiaryRepository
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(MainTab.WALL) }
    var showSyncWeb by remember { mutableStateOf(false) }
    var showCustomize by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var selectedHw by remember { mutableStateOf<HomeworkItem?>(null) }
    var selectedSubjectMarks by remember { mutableStateOf<SubjectMarks?>(null) }
    var quickSyncBusy by remember { mutableStateOf(false) }

    val status = remember(state.lessons) { ScheduleClock.evaluate(state.lessons) }
    val accent = Color(state.theme.accentHex)
    val isNothing = state.theme.style == AppStyle.NOTHING_DOT

    fun triggerFastPoll() {
        if (quickSyncBusy) return
        if (!state.isAuthenticated || state.endpoints.isEmpty()) {
            showSyncWeb = true
            return
        }
        scope.launch {
            quickSyncBusy = true
            val res = DirectApiSync.pollNow(context, repo, fullYear = false, notifyDiffs = true)
            quickSyncBusy = false
            if (res == SyncResult.NEEDS_LOGIN) {
                showSyncWeb = true
            }
        }
    }

    if (showSyncWeb) {
        SyncWebViewScreen(
            repo = repo,
            logs = state.syncLogs,
            onClose = { showSyncWeb = false }
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopStatusHeader(
                statusText = if (quickSyncBusy) "Обновляю данные..." else status.statusText,
                accent = accent,
                isAuthenticated = state.isAuthenticated,
                onSyncClick = { showSyncWeb = true },
                onThemeClick = { showCustomize = true }
            )

            Box(modifier = Modifier.weight(1f)) {
                when (activeTab) {
                    MainTab.WALL -> WallTabContent(
                        state = state,
                        status = status,
                        accent = accent,
                        isNothing = isNothing,
                        quickSyncBusy = quickSyncBusy,
                        onOpenSync = { showSyncWeb = true },
                        onFastPoll = { triggerFastPoll() },
                        onSelectHw = { selectedHw = it }
                    )
                    MainTab.HW -> HomeworkTabContent(
                        items = state.homework,
                        accent = accent,
                        onToggle = { id -> scope.launch { repo.toggleHomework(id) } }
                    )
                    MainTab.LESSONS -> LessonsTabContent(
                        state = state,
                        accent = accent,
                        onDelete = { id -> scope.launch { repo.deleteLesson(id) } }
                    )
                    MainTab.MARKS -> MarksTabContent(
                        state = state,
                        accent = accent,
                        quickSyncBusy = quickSyncBusy,
                        onOpenSync = { showSyncWeb = true },
                        onFastPoll = { triggerFastPoll() },
                        onSelectSubject = { selectedSubjectMarks = it }
                    )
                }
            }
        }

        BottomPillNavBar(
            activeTab = activeTab,
            accent = accent,
            isNothing = isNothing,
            onSelect = { activeTab = it },
            onAdd = { showAddDialog = true },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        )
    }

    selectedHw?.let { hw ->
        AlertDialog(
            onDismissRequest = { selectedHw = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(hw.subject, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Срок: ${hw.dueLabel}", color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(hw.task, color = MaterialTheme.colorScheme.onSurface)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch { repo.toggleHomework(hw.id) }
                        selectedHw = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent)
                ) {
                    Text("Готово", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedHw = null }) {
                    Text("Закрыть")
                }
            }
        )
    }

    selectedSubjectMarks?.let { sm ->
        val avg = String.format(Locale.US, "%.2f", sm.average)
        AlertDialog(
            onDismissRequest = { selectedSubjectMarks = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(sm.subject, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(avg, color = accent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Всего оценок: ${sm.marks.size}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                    if (sm.records.isNotEmpty()) {
                        sm.records.reversed().forEach { rec ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val meta = listOf(rec.date, rec.period).filter { it.isNotBlank() }.joinToString(" · ")
                                    Text(
                                        text = meta.ifBlank { "Без даты" },
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (rec.reason.isNotBlank()) {
                                        Text(
                                            text = rec.reason,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                                Text(
                                    text = rec.value.toString(),
                                    color = markColor(rec.value),
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    } else {
                        Text(
                            text = sm.marks.joinToString(", "),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 15.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedSubjectMarks = null }) { Text("Закрыть") }
            }
        )
    }

    if (showAddDialog) {
        QuickAddDialog(
            isLessonMode = activeTab == MainTab.LESSONS,
            accent = accent,
            onDismiss = { showAddDialog = false },
            onAddHw = { subj, task, days ->
                scope.launch { repo.addHomework(subj, task, days) }
                showAddDialog = false
            },
            onAddLesson = { day, num, subj, room, start, end ->
                scope.launch { repo.addLesson(day, num, subj, room, start, end) }
                showAddDialog = false
            }
        )
    }

    if (showCustomize) {
        ModalBottomSheet(
            onDismissRequest = { showCustomize = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            CustomizationSheet(
                state = state,
                status = status,
                onUpdate = { transform -> scope.launch { repo.updateTheme(transform) } }
            )
        }
    }
}

private fun markColor(m: Int): Color = when (m) {
    5 -> Color(0xFF00E676)
    4 -> Color(0xFF40C4FF)
    3 -> Color(0xFFFFAB40)
    else -> Color(0xFFFF5252)
}

@Composable
private fun TopStatusHeader(
    statusText: String,
    accent: Color,
    isAuthenticated: Boolean,
    onSyncClick: () -> Unit,
    onThemeClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        IconButton(onClick = onThemeClick) {
            Icon(Icons.Rounded.Palette, contentDescription = "Theme", tint = MaterialTheme.colorScheme.onBackground)
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isAuthenticated) Color(0xFF00E676) else accent)
                )
                Text(
                    text = statusText,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        IconButton(onClick = onSyncClick) {
            Icon(Icons.Rounded.Sync, contentDescription = "Sync VS", tint = accent)
        }
    }
}

@Composable
private fun WallTabContent(
    state: DiaryState,
    status: ru.vsdiary.custom.data.ActiveLessonStatus,
    accent: Color,
    isNothing: Boolean,
    quickSyncBusy: Boolean,
    onOpenSync: () -> Unit,
    onFastPoll: () -> Unit,
    onSelectHw: (HomeworkItem) -> Unit
) {
    val today = LocalDate.now()
    val ruLocale = Locale("ru")
    val dayStr = today.dayOfWeek.getDisplayName(TextStyle.SHORT, ruLocale).uppercase()
    val monthStr = today.month.getDisplayName(TextStyle.FULL, ruLocale).uppercase()
    val weekNum = today.get(WeekFields.ISO.weekOfWeekBasedYear())
    val parity = if (weekNum % 2 == 0) "ЧЁТ" else "НЕЧЁТ"
    val pendingHw = state.homework.count { !it.completed }
    val totalMarks = state.marks.sumOf { it.marks.size }
    val syncedDays = state.lessons.map { it.date }.filter { it.isNotEmpty() }.distinct().size

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$dayStr, ${today.dayOfMonth} $monthStr",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "НЕДЕЛЯ $weekNum · $parity",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(10.dp))
            DotMatrixClock(
                activeColor = MaterialTheme.colorScheme.onBackground,
                dimColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }

        item {
            WidgetPreviewCard(status = status, theme = state.theme)
        }

        item {
            Surface(
                onClick = onOpenSync,
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.isAuthenticated) "Виртуальная школа подключена" else "Войти в Виртуальную школу",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Синхр: ${state.lastSyncTime} · $syncedDays дн. · $totalMarks оц.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp
                        )
                        if (state.isAuthenticated && state.theme.liveSyncEnabled) {
                            Text(
                                text = "Живой мониторинг: каждые ${state.theme.liveSyncIntervalSec}с",
                                color = Color(0xFF00E676),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state.isAuthenticated && state.endpoints.isNotEmpty()) {
                            Surface(
                                onClick = onFastPoll,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Box(modifier = Modifier.padding(8.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.Bolt,
                                        contentDescription = "Instant Sync",
                                        tint = if (quickSyncBusy) Color(0xFFFFD600) else Color(0xFF00E676),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(accent)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("ВШ", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = ":: КАПЛИ · ДОМАШКА",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    letterSpacing = 1.3.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "$pendingHw КАПЕЛЬ",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    letterSpacing = 1.2.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            HomeworkBubbleCluster(
                items = state.homework,
                accentColor = accent,
                isNothingStyle = isNothing,
                onSelect = onSelectHw
            )
        }
    }
}

@Composable
private fun HomeworkTabContent(
    items: List<HomeworkItem>,
    accent: Color,
    onToggle: (String) -> Unit
) {
    var filter by remember { mutableIntStateOf(0) }
    val filtered = when (filter) {
        1 -> items.filterNot { it.completed }
        2 -> items.filter { it.completed }
        else -> items
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Все", "Активные", "Готово").forEachIndexed { idx, label ->
                    val selected = filter == idx
                    Surface(
                        onClick = { filter = idx },
                        shape = CircleShape,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    ) {
                        Text(
                            text = label,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        items(filtered, key = { it.id }) { hw ->
            Surface(
                onClick = { onToggle(hw.id) },
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (hw.completed) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (hw.completed) Color(0xFF00E676) else accent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = hw.subject,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                textDecoration = if (hw.completed) TextDecoration.LineThrough else TextDecoration.None
                            )
                            Text(
                                text = hw.dueLabel,
                                color = if (hw.daysLeft == 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = hw.task,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LessonsTabContent(
    state: DiaryState,
    accent: Color,
    onDelete: (String) -> Unit
) {
    val today = LocalDate.now()
    var selectedDate by remember {
        mutableStateOf(if (today.dayOfWeek == java.time.DayOfWeek.SUNDAY) today.plusDays(1) else today)
    }
    var showPicker by remember { mutableStateOf(false) }
    val ruLoc = Locale("ru")
    val monday = selectedDate.minusDays((selectedDate.dayOfWeek.value - 1).toLong())
    val weekDays = (0..5).map { monday.plusDays(it.toLong()) }
    val dayLessons = ScheduleClock.lessonsOn(state.lessons, selectedDate)
    val hasDated = state.lessons.any { it.date.isNotEmpty() }
    val dateLabel = selectedDate
        .format(DateTimeFormatter.ofPattern("EEEE, d MMMM", ruLoc))
        .replaceFirstChar { it.uppercase() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Уроки",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                if (selectedDate != today) {
                    TextButton(onClick = { selectedDate = today }) { Text("Сегодня") }
                }
                IconButton(onClick = { showPicker = true }) {
                    Icon(
                        Icons.Rounded.CalendarMonth,
                        contentDescription = "Выбрать дату",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { selectedDate = selectedDate.minusWeeks(1) }) {
                    Icon(
                        Icons.Rounded.ChevronLeft,
                        contentDescription = "Предыдущая неделя",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Text(
                    text = dateLabel,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
                IconButton(onClick = { selectedDate = selectedDate.plusWeeks(1) }) {
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = "Следующая неделя",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                weekDays.forEach { d ->
                    val active = d == selectedDate
                    val isToday = d == today
                    Box(
                        modifier = Modifier
                            .width(46.dp)
                            .height(56.dp)
                            .clip(RoundedCornerShape(23.dp))
                            .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .border(
                                1.dp,
                                if (isToday && !active) accent else MaterialTheme.colorScheme.outline,
                                RoundedCornerShape(23.dp)
                            )
                            .clickable { selectedDate = d },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = d.dayOfWeek.getDisplayName(TextStyle.SHORT, ruLoc)
                                    .replaceFirstChar { it.uppercase() },
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                            Text(
                                text = d.dayOfMonth.toString(),
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            }
        }

        if (dayLessons.isEmpty()) {
            item {
                Text(
                    text = if (hasDated) "На эту дату уроков нет или она ещё не синхронизирована" else "Уроков нет",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 24.dp)
                )
            }
        }

        items(dayLessons, key = { it.id }) { lesson ->
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = lesson.number.toString(),
                            color = accent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = lesson.subject,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = "${lesson.startTime} – ${lesson.endTime}  ·  каб. ${lesson.room}" +
                                if (lesson.mark.isNotBlank()) "  ·  оценка ${lesson.mark}" else "",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp
                        )
                        if (lesson.homework.isNotBlank()) {
                            Text(
                                text = "ДЗ: ${lesson.homework}",
                                color = accent,
                                fontSize = 12.sp,
                                maxLines = 2
                            )
                        }
                    }
                    IconButton(onClick = { onDelete(lesson.id) }) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showPicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDate
                .atStartOfDay(java.time.ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { ms ->
                        selectedDate = java.time.Instant.ofEpochMilli(ms)
                            .atZone(java.time.ZoneOffset.UTC)
                            .toLocalDate()
                    }
                    showPicker = false
                }) { Text("Выбрать") }
            },
            dismissButton = {
                TextButton(onClick = { showPicker = false }) { Text("Отмена") }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarksTabContent(
    state: DiaryState,
    accent: Color,
    quickSyncBusy: Boolean,
    onOpenSync: () -> Unit,
    onFastPoll: () -> Unit,
    onSelectSubject: (SubjectMarks) -> Unit
) {
    val allNums = state.marks.flatMap { it.marks }
    val globalAvg = if (allNums.isNotEmpty()) String.format(Locale.US, "%.2f", allNums.average()) else "—"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Оценки",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Всего ${allNums.size} оц. · ср. балл $globalAvg",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.isAuthenticated && state.endpoints.isNotEmpty()) {
                        Surface(
                            onClick = onFastPoll,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        ) {
                            Text(
                                text = if (quickSyncBusy) "..." else "Обновить",
                                color = Color(0xFF00E676),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                    Surface(
                        onClick = onOpenSync,
                        shape = CircleShape,
                        color = accent
                    ) {
                        Text(
                            text = "Весь год",
                            color = Color.Black,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        items(state.marks) { item ->
            val avg = String.format(Locale.US, "%.2f", item.average)
            val avgColor = when {
                item.average >= 4.5 -> Color(0xFF00E676)
                item.average >= 3.5 -> Color(0xFFFFD600)
                else -> Color(0xFFFF5252)
            }
            Surface(
                onClick = { onSelectSubject(item) },
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "${item.subject} (${item.marks.size})",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item.marks.forEach { m ->
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = m.toString(),
                                        color = markColor(m),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = avg,
                        color = avgColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomPillNavBar(
    activeTab: MainTab,
    accent: Color,
    isNothing: Boolean,
    onSelect: (MainTab) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                .padding(5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MainTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(
                            when {
                                selected && isNothing -> Color.White
                                selected -> accent
                                else -> Color.Transparent
                            }
                        )
                        .clickable { onSelect(tab) }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tab.title,
                        color = if (selected) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(if (isNothing) Color.White else accent)
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "Add", tint = Color.Black, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun CustomizationSheet(
    state: DiaryState,
    status: ru.vsdiary.custom.data.ActiveLessonStatus,
    onUpdate: ((ru.vsdiary.custom.data.ThemeConfig) -> ru.vsdiary.custom.data.ThemeConfig) -> Unit
) {
    val theme = state.theme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Кастомизация и мониторинг", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        WidgetPreviewCard(status = status, theme = theme)

        Text("Мгновенные обновления и пуши", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Живой мониторинг оценок и ДЗ", fontWeight = FontWeight.SemiBold)
                Text("Прямой опрос API в фоне без задержки 15 мин", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(
                checked = theme.liveSyncEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(liveSyncEnabled = v) } }
            )
        }

        if (theme.liveSyncEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(60 to "60 сек", 180 to "3 мин", 300 to "5 мин").forEach { (sec, label) ->
                    val active = theme.liveSyncIntervalSec == sec
                    Surface(
                        onClick = { onUpdate { it.copy(liveSyncIntervalSec = sec) } },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) Color(theme.accentHex) else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = label,
                            color = if (active) Color.Black else MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Уведомления о новых оценках")
            Switch(
                checked = theme.notifyOnNewMarks,
                onCheckedChange = { v -> onUpdate { it.copy(notifyOnNewMarks = v) } }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Уведомления о новом ДЗ")
            Switch(
                checked = theme.notifyOnNewHomework,
                onCheckedChange = { v -> onUpdate { it.copy(notifyOnNewHomework = v) } }
            )
        }

        Text("Стиль интерфейса", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                AppStyle.NOTHING_DOT to "Nothing Dot",
                AppStyle.MATERIAL_3 to "Material 3",
                AppStyle.AMOLED_NEON to "AMOLED"
            ).forEach { (style, name) ->
                val active = theme.style == style
                Surface(
                    onClick = { onUpdate { it.copy(style = style) } },
                    shape = RoundedCornerShape(14.dp),
                    color = if (active) Color(theme.accentHex) else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = name,
                        color = if (active) Color.Black else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                    )
                }
            }
        }

        Text("Акцентный цвет", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ACCENT_PRESETS.forEach { (hex, _) ->
                val selected = theme.accentHex == hex
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .border(if (selected) 3.dp else 1.dp, Color.White, CircleShape)
                        .clickable { onUpdate { it.copy(accentHex = hex) } }
                )
            }
        }

        if (theme.style == AppStyle.MATERIAL_3) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Material You (цвета обоев)")
                Switch(
                    checked = theme.useDynamicColor,
                    onCheckedChange = { v -> onUpdate { it.copy(useDynamicColor = v) } }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Показывать кабинеты в виджете")
            Switch(
                checked = theme.showRoomNumbers,
                onCheckedChange = { v -> onUpdate { it.copy(showRoomNumbers = v) } }
            )
        }

        Column {
            Text("Прозрачность виджета: ${(theme.widgetAlpha * 100).toInt()}%", fontSize = 13.sp)
            Slider(
                value = theme.widgetAlpha,
                onValueChange = { v -> onUpdate { it.copy(widgetAlpha = v) } },
                valueRange = 0.45f..1f
            )
        }

        Column {
            Text("Скругление виджета: ${theme.widgetCornerDp} dp", fontSize = 13.sp)
            Slider(
                value = theme.widgetCornerDp.toFloat(),
                onValueChange = { v -> onUpdate { it.copy(widgetCornerDp = v.toInt()) } },
                valueRange = 12f..32f
            )
        }

        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun QuickAddDialog(
    isLessonMode: Boolean,
    accent: Color,
    onDismiss: () -> Unit,
    onAddHw: (String, String, Int) -> Unit,
    onAddLesson: (Int, Int, String, String, String, String) -> Unit
) {
    var subject by remember { mutableStateOf("") }
    var taskOrRoom by remember { mutableStateOf("") }
    var numOrDays by remember { mutableStateOf("1") }
    var startTime by remember { mutableStateOf("08:30") }
    var endTime by remember { mutableStateOf("09:15") }
    var addLessonToggle by remember { mutableStateOf(isLessonMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(if (addLessonToggle) "Добавить урок" else "Добавить домашку", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = addLessonToggle, onCheckedChange = { addLessonToggle = it })
                    Text("Режим урока (иначе ДЗ)", fontSize = 13.sp)
                }
                OutlinedTextField(
                    value = subject,
                    onValueChange = { subject = it },
                    label = { Text("Предмет") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = taskOrRoom,
                    onValueChange = { taskOrRoom = it },
                    label = { Text(if (addLessonToggle) "Кабинет" else "Задание") }
                )
                OutlinedTextField(
                    value = numOrDays,
                    onValueChange = { numOrDays = it },
                    label = { Text(if (addLessonToggle) "Номер урока (1-8)" else "Через сколько дней") },
                    singleLine = true
                )
                if (addLessonToggle) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = startTime,
                            onValueChange = { startTime = it },
                            label = { Text("Начало") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = endTime,
                            onValueChange = { endTime = it },
                            label = { Text("Конец") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (subject.isBlank()) return@Button
                    if (addLessonToggle) {
                        onAddLesson(
                            ScheduleClock.todayIndex(),
                            numOrDays.toIntOrNull() ?: 1,
                            subject.trim(),
                            taskOrRoom.ifBlank { "—" }.trim(),
                            startTime.trim(),
                            endTime.trim()
                        )
                    } else {
                        onAddHw(
                            subject.trim(),
                            taskOrRoom.ifBlank { "Повторить тему" }.trim(),
                            numOrDays.toIntOrNull() ?: 1
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) {
                Text("Сохранить", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
