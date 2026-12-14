package ru.shagzashagom

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
internal fun currentProgressDate(): LocalDate {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val date by produceState(LocalDate.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val now = ZonedDateTime.now()
                value = now.toLocalDate()
                val midnight = value.plusDays(1).atStartOfDay(now.zone)
                delay(Duration.between(now, midnight).toMillis().coerceIn(1, 60_000))
            }
        }
    }
    return date
}

private val monthAndYear = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("ru-RU"))
private val dayAndMonth = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru-RU"))

internal fun ProgressInterval.display(): String {
    val first = when {
        start.year != end.year -> start.format(monthAndYear)
        start.month != end.month -> start.format(dayAndMonth)
        else -> start.dayOfMonth.toString()
    }
    return "$first – ${end.format(monthAndYear)}"
}
internal fun Int.deltaLabel(): String = when {
    this > 0 -> "↑ +$this п. п."
    this < 0 -> "↓ −${-this} п. п."
    else -> "→ 0 п. п."
}

@Composable
internal fun ProgressScreen(store: Store, patientId: String, specialist: Boolean = false) = key(patientId) {
    val today = currentProgressDate()
    val revision by store.treatmentChanges.collectAsStateWithLifecycle()
    val loaded by produceState<Result<TreatmentAnalytics>?>(null, store, patientId, revision, today) {
        value = withContext(Dispatchers.IO) { runCatching { store.analytics(patientId, today) } }
    }
    val data = loaded?.getOrNull()
    val title = if (specialist) "Аналитика пациента" else "Мой прогресс"
    val patientName = if (specialist) remember(store, patientId, revision) {
        runCatching { store.patient(patientId).name }.getOrNull()
    } else null
    Page(title, patientName) {
        if (data == null) {
            val failure = loaded?.exceptionOrNull()
            if (failure == null) CircularProgressIndicator(Modifier.size(28.dp))
            else ErrorLine(errorText(failure))
        } else TreatmentProgressContent(store, patientId, data, specialist)
    }
}

private enum class ProgressSection(val label: String) {
    WEEK("Неделя"), TRENDS("Динамика"), REPORTS("Отчёты")
}

@Composable
private fun TreatmentProgressContent(store: Store, patientId: String, data: TreatmentAnalytics, specialist: Boolean) {
    var section by rememberSaveable { mutableStateOf(ProgressSection.WEEK) }
    var chosenDate by rememberSaveable { mutableStateOf<String?>(null) }
    var exerciseId by rememberSaveable { mutableStateOf<String?>(null) }
    var compareMonths by rememberSaveable { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth().selectableGroup()) {
        for (entry in ProgressSection.entries) {
            val active = entry == section
            Column(
                Modifier.weight(1f).selectable(active, role = SemanticRole.Tab) { section = entry },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
                    Text(entry.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(thickness = if (active) 3.dp else 1.dp,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }

    when (section) {
        ProgressSection.WEEK -> {
            val date = chosenDate?.let(LocalDate::parse) ?: data.today
            val days = remember(data, monday(date)) { data.week(date) }
            val summary = remember(data, days) { data.summary(days) }
            val exercises = remember(data, days) { data.exercises(days) }
            WeekCalendar(days, date, data.today) {
                if (monday(it) != monday(date)) exerciseId = null
                chosenDate = if (it == data.today) null else it.toString()
            }
            CompletionPanel(summary.completion)
            if (summary.completion.assigned > 0) {
                QualityPanel(summary.quality)
                SectionTitle("По упражнениям")
                Text("Выберите столбец, чтобы посмотреть занятия и оценки.", style = MaterialTheme.typography.bodyMedium)
                ExerciseBars(exercises, exerciseId) { exerciseId = if (it == exerciseId) null else it }
                val selected = exercises.firstOrNull { it.exercise.id == exerciseId }
                if (selected != null) {
                    Panel {
                        Text(selected.exercise.title, style = MaterialTheme.typography.titleMedium)
                        Text("Выполнено ${selected.reports.size} из ${selected.occurrences.size}")
                        for (occurrence in selected.occurrences) {
                            RecordRow(occurrence.task.date.format(dayAndMonth), occurrence.displayStatus())
                        }
                    }
                    for (report in selected.reports.asReversed()) key(report.key) {
                        ReportCard(store, report, canReview = specialist)
                    }
                }
            }
        }
        ProgressSection.TRENDS -> {
            val comparison = remember(data, compareMonths) {
                if (compareMonths) data.monthlyComparison() else data.weeklyComparison()
            }
            SectionTitle("Сравнение периодов")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !compareMonths, onClick = { compareMonths = false },
                    label = { Text("Недели") }, modifier = Modifier.heightIn(min = 48.dp))
                FilterChip(selected = compareMonths, onClick = { compareMonths = true },
                    label = { Text("Месяцы") }, modifier = Modifier.heightIn(min = 48.dp))
            }
            ComparePeriod(comparison, compareMonths)
            ProgressHistory(data)
            RivermeadProgress(store, patientId)
        }
        ProgressSection.REPORTS -> {
            SectionTitle("История отчётов")
            ProgressReports(store, data.reportHistory, specialist)
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

private fun Occurrence.displayStatus(): String {
    if (report == null) return status.label
    return report.quality?.let { "Выполнено · ${it.label}" } ?: "Выполнено · Без оценки"
}

@Composable
private fun RecordRow(label: String, value: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val valueWidth = maxWidth * 0.48f
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, Modifier.widthIn(max = valueWidth), textAlign = TextAlign.End,
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WeekCalendar(days: List<ProgressDay>, date: LocalDate, today: LocalDate, choose: (LocalDate) -> Unit) {
    val selected = days.first { it.date == date }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(weekInterval(date).display(), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { choose(date.minusWeeks(1)) }) {
                Icon(painterResource(R.drawable.ic_chat_back), "Предыдущая неделя")
            }
            IconButton(onClick = { choose(date.plusWeeks(1)) }) {
                Icon(painterResource(R.drawable.ic_chat_back), "Следующая неделя", Modifier.rotate(180f))
            }
        }
        WeekStrip(days.map { it.date to it.status }, date, choose)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(date.format(DateFormats.full), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (date != today) TextButton(onClick = { choose(today) }) { Text("Сегодня") }
        }
        if (selected.occurrences.isEmpty()) Text("На этот день заданий нет.", color = colors.onSurfaceVariant)
        for (entry in selected.occurrences) RecordRow(entry.task.exercise.title, entry.displayStatus())
    }
}

@Composable
private fun CompletionPanel(counts: Completion) {
    HorizontalDivider()
    SectionTitle("Выполнение за неделю")
    if (counts.assigned == 0) {
        Text("На этой неделе упражнений нет.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val completedOrMissed = listOf(
        ChartValue("Выполнено", counts.done, ProgressTone.POSITIVE),
        ChartValue("Пропущено", counts.missed, ProgressTone.NEGATIVE),
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        val percent = counts.percent
        if (percent != null) {
            ProportionChart(completedOrMissed)
            ChartLegend(completedOrMissed)
            RecordRow("Выполнение по итогам занятий", "$percent %")
        }
        if (counts.today > 0) RecordRow("Осталось на сегодня", counts.today.toString())
        if (counts.planned > 0) RecordRow("Предстоит до конца недели", counts.planned.toString())
    }
}

@Composable
private fun QualityPanel(counts: QualityCounts) {
    HorizontalDivider()
    SectionTitle("Оценки специалиста")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (counts.rated > 0) {
            val values = counts.values()
            ProportionChart(values)
            ChartLegend(values)
        }
        when {
            counts.unrated > 0 -> RecordRow("Отчёты без оценки", counts.unrated.toString())
            counts.rated == 0 -> Text("Оценки появятся после проверки отчётов.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ComparePeriod(comparison: PeriodComparison, months: Boolean) {
    val recent = comparison.recent
    val previous = comparison.previous
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (months) "Два последних завершённых месяца" else "Две последние завершённые недели",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (recent.completion.percent == null && previous.completion.percent == null &&
            recent.quality.rated == 0 && previous.quality.rated == 0) {
            Text("С ${previous.interval.start.format(monthAndYear)} по ${recent.interval.end.format(monthAndYear)} заданий не было.")
            return@Column
        }
        CompareValues("Выполнено заданий", previous.interval, previous.completion.percent,
            recent.interval, recent.completion.percent, comparison.completionDelta)
        HorizontalDivider()
        CompareValues("Доля оценок «Хорошо»", previous.interval, previous.quality.goodPercent,
            recent.interval, recent.quality.goodPercent, comparison.qualityDelta)
        if (recent.quality.rated > 0 || previous.quality.rated > 0) {
            Text("Оценённых отчётов в первом периоде — ${previous.quality.rated}, во втором — ${recent.quality.rated}.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CompareValues(title: String, earlier: ProgressInterval, earlierValue: Int?,
                          latest: ProgressInterval, latestValue: Int?, change: Int?) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    if (earlierValue == null && latestValue == null) {
        Text("За оба периода данных нет.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    RecordRow(earlier.display(), earlierValue?.let { "$it %" } ?: "Нет данных")
    RecordRow(latest.display(), latestValue?.let { "$it %" } ?: "Нет данных")
    if (change != null) {
        val tone = when {
            change > 0 -> ProgressTone.POSITIVE
            change < 0 -> ProgressTone.NEGATIVE
            else -> ProgressTone.MUTED
        }
        Text("Изменение ${change.deltaLabel()}", color = tone.color(), style = MaterialTheme.typography.titleMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressHistory(data: TreatmentAnalytics) {
    var mode by rememberSaveable { mutableStateOf(HistoryPeriod.WEEKS) }
    var showValues by rememberSaveable { mutableStateOf(false) }
    val result by produceState<Pair<HistoryPeriod, List<PeriodProgress>>?>(null, data, mode) {
        val selection = mode
        value = selection to withContext(Dispatchers.Default) { data.history(selection) }
    }
    val points = result?.takeIf { it.first == mode }?.second
    Panel {
        Text("История выполнения", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (entry in HistoryPeriod.entries) FilterChip(
                selected = entry == mode, onClick = { mode = entry }, label = { Text(entry.label) }, modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        when {
            points == null -> CircularProgressIndicator(Modifier.size(24.dp))
            points.none { it.completion.percent != null } -> Text("Пока нет данных за завершённые периоды.")
            else -> {
                CompletionHistoryChart(points, mode)
                if (mode == HistoryPeriod.ALL) Text("Текущий месяц показан по сегодняшнюю дату.", style = MaterialTheme.typography.bodyMedium)
                SecondaryButton(if (showValues) "Скрыть значения" else "Показать значения") { showValues = !showValues }
                if (showValues) for (point in points.asReversed()) {
                    Text("${point.interval.display()} · ${point.completion.percent?.let { "$it%" } ?: "нет данных"}",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressReports(store: Store, reports: List<Report>, specialist: Boolean) {
    if (reports.isEmpty()) {
        Text("Здесь появятся отчёты о выполненных упражнениях.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    var unratedOnly by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable(unratedOnly) { mutableIntStateOf(8) }
    val unrated = remember(reports) { reports.filter { it.quality == null } }
    val visible = if (unratedOnly) unrated else reports
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = !unratedOnly, onClick = { unratedOnly = false }, label = { Text("Все · ${reports.size}") },
            modifier = Modifier.heightIn(min = 48.dp))
        FilterChip(selected = unratedOnly, onClick = { unratedOnly = true }, label = { Text("Без оценки · ${unrated.size}") },
            modifier = Modifier.heightIn(min = 48.dp))
    }
    if (visible.isEmpty()) Text("Специалист оценил все отчёты.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (report in visible.take(limit)) key(report.key) {
        ReportCard(store, report, canReview = specialist)
    }
    if (visible.size > limit) SecondaryButton("Показать ещё отчёты") { limit += 8 }
}
