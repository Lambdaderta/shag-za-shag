package ru.shagzashagom

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first

internal enum class ProgressTone(val light: Long, val dark: Long) {
    POSITIVE(0xFF15634F, 0xFF87D9B7),
    PARTIAL(0xFF8B4D11, 0xFFFFC488),
    NEGATIVE(0xFF9D3441, 0xFFFFAEB8),
    PLANNED(0xFF285E83, 0xFFACD3F3),
    MUTED(0xFF526969, 0xFFB9CBCD);

    @Composable fun color() = Color(if (LocalDarkAppearance.current) dark else light)
}

internal fun DayProgress.tone() = when (this) {
    DayProgress.DONE -> ProgressTone.POSITIVE
    DayProgress.PARTIAL, DayProgress.TODAY -> ProgressTone.PARTIAL
    DayProgress.MISSED -> ProgressTone.NEGATIVE
    DayProgress.PLANNED -> ProgressTone.PLANNED
    DayProgress.EMPTY -> ProgressTone.MUTED
}

internal data class ChartValue(val label: String, val count: Int, val tone: ProgressTone)

internal fun QualityCounts.values() = listOf(
    ChartValue("Хорошо", good, ProgressTone.POSITIVE),
    ChartValue("Средне", fair, ProgressTone.PARTIAL),
    ChartValue("Плохо", poor, ProgressTone.NEGATIVE),
)

private val weekdayLabels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

@Composable
internal fun WeekStrip(days: List<Pair<LocalDate, DayProgress>>, date: LocalDate, choose: (LocalDate) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minTileWidth = maxOf(44.dp, 34.dp * LocalDensity.current.fontScale)
        val tile = maxOf(maxWidth / 7f, minTileWidth)
        val scroll = rememberScrollState()
        val density = LocalDensity.current
        // On compact screens keep the selected day in view, including Sunday on first open.
        val dayIndex = date.dayOfWeek.value - 1
        val viewport = maxWidth
        LaunchedEffect(date, tile, viewport) {
            with(density) {
                val left = (tile * dayIndex).roundToPx()
                val right = (tile * (dayIndex + 1)).roundToPx()
                scroll.scrollTo(scroll.value.coerceIn((right - viewport.roundToPx()).coerceIn(0, left), left))
            }
        }
        Row(Modifier.horizontalScroll(scroll).selectableGroup()) {
            for ((day, status) in days) {
                val active = day == date
                val ink = if (active) colors.onPrimary else colors.onSurface
                Column(
                    Modifier.width(tile).background(if (active) colors.primary else colors.surfaceContainerLow,
                        MaterialTheme.shapes.small)
                        .selectable(active, role = Role.Tab) { choose(day) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(Modifier.clearAndSetSemantics {
                        contentDescription = "${day.format(DateFormats.full)}, ${status.label}"
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(weekdayLabels[day.dayOfWeek.value - 1], color = ink, style = MaterialTheme.typography.labelMedium)
                        Text(day.dayOfMonth.toString(), color = ink, style = MaterialTheme.typography.titleLarge)
                        Text(status.mark, color = if (active) ink else status.tone().color(),
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PortfolioWeek(patients: List<PatientOverview>, today: LocalDate) {
    val week = remember(patients, today) {
        val start = patients.firstOrNull()?.currentWeek?.interval?.start ?: monday(today)
        List(7) { index ->
            val date = start.plusDays(index.toLong())
            val totals = patients.fold(Completion()) { sum, row -> sum + row.dailyCompletion.getValue(date) }
            date to totals
        }
    }
    var selected by rememberSaveable(today.toString()) { mutableIntStateOf(today.dayOfWeek.value - 1) }
    val (date, counts) = week[selected]
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WeekStrip(week.map { it.first to it.second.dayStatus }, date) { selected = it.dayOfWeek.value - 1 }
        Text(date.format(DateFormats.full), style = MaterialTheme.typography.titleMedium)
        val items = buildList {
            if (counts.done > 0) add("Выполнено ${counts.done}")
            if (counts.missed > 0) add("Пропущено ${counts.missed}")
            if (counts.today > 0) add("Осталось ${counts.today}")
            if (counts.planned > 0) add("Запланировано ${counts.planned}")
        }
        Text(if (items.isEmpty()) "На этот день заданий нет." else items.joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun ChartLegend(values: List<ChartValue>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (value in values) Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(10.dp).background(value.tone.color(), RoundedCornerShape(3.dp)))
            Text(value.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value.count.toString(), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun ProportionChart(values: List<ChartValue>) {
    Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (entry in values) {
            if (entry.count > 0) Box(Modifier.weight(entry.count.toFloat()).fillMaxHeight().background(entry.tone.color()))
        }
    }
}

@Composable
internal fun ExerciseBars(rows: List<ExerciseProgress>, selected: String?, choose: (String) -> Unit) {
    val maximum = rows.maxOfOrNull { it.reports.size }?.coerceAtLeast(1) ?: 1
    val labels = listOf(
        ChartValue("Хорошо", 0, ProgressTone.POSITIVE), ChartValue("Средне", 0, ProgressTone.PARTIAL),
        ChartValue("Плохо", 0, ProgressTone.NEGATIVE), ChartValue("Не оценено", 0, ProgressTone.MUTED)
    )
    val colors = labels.map { it.tone.color() }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val tint = MaterialTheme.colorScheme.secondaryContainer
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.height(124.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            Text(maximum.toString(), style = MaterialTheme.typography.labelMedium)
            Text("0", style = MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (row in rows) {
                val id = row.exercise.id
                val isSelected = selected == id
                val q = row.quality
                val series = listOf(q.good, q.fair, q.poor, q.unrated)
                Column(
                    Modifier.width(105.dp).background(if (isSelected) tint else Color.Transparent, RoundedCornerShape(12.dp))
                        .selectable(isSelected, role = Role.Tab) { choose(id) }
                        .padding(horizontal = 5.dp, vertical = 4.dp)
                        .semantics {
                            contentDescription = "${row.exercise.title}. Выполнено ${row.reports.size} из ${row.occurrences.size}. Хорошо ${q.good}, средне ${q.fair}, плохо ${q.poor}, без оценки ${q.unrated}."
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Canvas(Modifier.fillMaxWidth().height(112.dp)) {
                        drawLine(grid, Offset(0f, size.height - 1), Offset(size.width, size.height - 1))
                        val barWidth = 34.dp.toPx()
                        var bottom = size.height - 1
                        for ((index, count) in series.withIndex()) {
                            val height = (size.height - 2) * count / maximum
                            if (height > 0f) drawRect(colors[index], Offset((size.width - barWidth) / 2, bottom - height), Size(barWidth, height))
                            bottom -= height
                        }
                    }
                    Text("${row.reports.size} из ${row.occurrences.size}", style = MaterialTheme.typography.labelLarge)
                    Text(row.exercise.title, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (label in labels) Text("■ ${label.label}", style = MaterialTheme.typography.labelMedium, color = label.tone.color())
    }
}

private val axisWeekDate = DateTimeFormatter.ofPattern("dd.MM")
private val axisMonthDate = DateTimeFormatter.ofPattern("MM.yy")

@Composable
internal fun CompletionHistoryChart(values: List<PeriodProgress>, mode: HistoryPeriod) {
    val accent = MaterialTheme.colorScheme.secondary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val formatter = if (mode == HistoryPeriod.WEEKS) axisWeekDate else axisMonthDate
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.height(132.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            for (label in listOf("100%", "50%", "0%")) Text(label, style = MaterialTheme.typography.labelMedium)
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val chartWidth = maxOf(maxWidth, 54.dp * values.size)
            val scroll = rememberScrollState()
            LaunchedEffect(values, mode, chartWidth) {
                val end = snapshotFlow { scroll.maxValue }.first { it < Int.MAX_VALUE }
                scroll.scrollTo(end)
            }
            Column(Modifier.horizontalScroll(scroll).width(chartWidth)) {
                Canvas(
                    Modifier.fillMaxWidth().height(132.dp).semantics { contentDescription = "График процента выполнения по периодам" }
                ) {
                    val inset = 8.dp.toPx()
                    val height = size.height - inset * 2
                    for (step in 0..2) {
                        val y = inset + height * step / 2
                        drawLine(grid, Offset(0f, y), Offset(size.width, y))
                    }
                    val width = size.width / values.size
                    val points = values.mapIndexed { index, period ->
                        period.completion.percent?.let { Offset(width * (index + 0.5f), inset + height * (100 - it) / 100) }
                    }
                    points.zipWithNext().forEach { (from, to) ->
                        if (from != null && to != null) drawLine(accent, from, to, 3.dp.toPx(), StrokeCap.Round)
                    }
                    points.filterNotNull().forEach { drawCircle(accent, 4.dp.toPx(), it) }
                }
                Row(Modifier.fillMaxWidth()) {
                    for (period in values) Text(
                        period.interval.start.format(formatter), Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1,
                    )
                }
            }
        }
    }
}
