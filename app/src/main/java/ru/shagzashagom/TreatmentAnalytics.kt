package ru.shagzashagom

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

enum class ExerciseQuality(val label: String) {
    GOOD("Хорошо"), FAIR("Средне"), POOR("Плохо")
}

internal enum class TaskProgress(val label: String, val mark: String) {
    DONE("Выполнено", "✓"), MISSED("Пропущено", "×"),
    TODAY("На сегодня", "•"), PLANNED("Запланировано", "›")
}

internal enum class DayProgress(val label: String, val mark: String) {
    DONE("Всё выполнено", "✓"), PARTIAL("Выполнено частично", "◐"),
    MISSED("Пропущено", "×"), TODAY("На сегодня", "•"),
    PLANNED("Запланировано", "›"), EMPTY("Нет заданий", "–")
}

internal data class Occurrence(val task: Task, val report: Report?, val status: TaskProgress)

internal data class ProgressDay(val date: LocalDate, val occurrences: List<Occurrence>) {
    val status: DayProgress get() = completionOf(occurrences).dayStatus
}

internal data class Completion(val done: Int = 0, val missed: Int = 0, val today: Int = 0, val planned: Int = 0) {
    val assigned get() = done + missed + today + planned
    val percent get() = percentOf(done, done + missed)
    val dayStatus: DayProgress get() = when {
        assigned == 0 -> DayProgress.EMPTY
        done == assigned -> DayProgress.DONE
        done > 0 -> DayProgress.PARTIAL
        missed > 0 -> DayProgress.MISSED
        today > 0 -> DayProgress.TODAY
        else -> DayProgress.PLANNED
    }

    operator fun plus(other: Completion) =
        Completion(done + other.done, missed + other.missed, today + other.today, planned + other.planned)
}

internal data class QualityCounts(val good: Int, val fair: Int, val poor: Int, val unrated: Int) {
    val rated get() = good + fair + poor
    val goodPercent get() = percentOf(good, rated)
}

internal data class ProgressInterval(val start: LocalDate, val end: LocalDate) {
    init { require(start <= end) }
}

internal data class PeriodProgress(val interval: ProgressInterval, val completion: Completion, val quality: QualityCounts)
internal data class PeriodComparison(val recent: PeriodProgress, val previous: PeriodProgress) {
    val completionDelta get() = difference(recent.completion.percent, previous.completion.percent)
    val qualityDelta get() = difference(recent.quality.goodPercent, previous.quality.goodPercent)
}

internal data class ExerciseProgress(val exercise: Exercise, val occurrences: List<Occurrence>) {
    val reports = occurrences.mapNotNull(Occurrence::report)
    val quality = qualityOf(reports)
}

internal data class PatientOverview(
    val patient: Patient, val currentWeek: PeriodProgress, val weeklyChange: PeriodComparison, val newReports: Int,
    val dailyCompletion: Map<LocalDate, Completion>,
)

internal enum class HistoryPeriod(val label: String) {
    WEEKS("По неделям"), MONTHS("По месяцам"), ALL("Вся история")
}

internal fun monday(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
internal fun weekInterval(date: LocalDate): ProgressInterval = monday(date).let { ProgressInterval(it, it.plusDays(6)) }
internal fun monthInterval(date: YearMonth): ProgressInterval = ProgressInterval(date.atDay(1), date.atEndOfMonth())

internal fun completionOf(occurrences: Iterable<Occurrence>): Completion {
    var done = 0
    var missed = 0
    var today = 0
    var planned = 0
    for (occurrence in occurrences) when (occurrence.status) {
        TaskProgress.DONE -> done++
        TaskProgress.MISSED -> missed++
        TaskProgress.TODAY -> today++
        TaskProgress.PLANNED -> planned++
    }
    return Completion(done, missed, today, planned)
}

private fun qualityOf(reports: Iterable<Report>): QualityCounts {
    var good = 0
    var fair = 0
    var poor = 0
    var unrated = 0
    for (report in reports) when (report.quality) {
        ExerciseQuality.GOOD -> good++
        ExerciseQuality.FAIR -> fair++
        ExerciseQuality.POOR -> poor++
        null -> unrated++
    }
    return QualityCounts(good, fair, poor, unrated)
}

private fun percentOf(value: Int, total: Int): Int? = if (total == 0) null else (100.0 * value / total).roundToInt()
private fun difference(recent: Int?, previous: Int?): Int? = if (recent == null || previous == null) null else recent - previous

/** Resolves the same plan revisions for the schedule and for the analytical views. */
internal class TaskSchedule(private val plans: List<Plan>, reports: List<Report>) {
    private val byId = plans.associateBy(Plan::id)
    private val reportsByDay = reports.groupBy(Report::date).mapValues { (_, items) -> items.associateBy(Report::key) }
    val firstDay = plans.minOfOrNull(Plan::start)
    val reportHistory = reports

    fun reportsOn(date: LocalDate): Map<String, Report> = reportsByDay[date].orEmpty()

    fun tasks(date: LocalDate): List<Task> {
        val keys = reportsOn(date).keys
        val current = tasksOnDate(planForDate(plans, date), date, keys)
        if (keys.isEmpty()) return current
        val completed = keys.asSequence().map { it.substringBefore('/') }.distinct().mapNotNull(byId::get)
            .flatMap { tasksOnDate(it, date, keys) }.filter(Task::done).toList()
        val preserved = completed.mapTo(HashSet()) { it.exercise.id }
        return completed + current.filter { it.exercise.id !in preserved }
    }
}

/** A read-only view for one patient anchored to a local calendar date. */
internal class TreatmentAnalytics(private val schedule: TaskSchedule, val today: LocalDate) {
    val reportHistory: List<Report> get() = schedule.reportHistory

    fun day(date: LocalDate): ProgressDay = ProgressDay(date, schedule.tasks(date).map { task ->
        val report = schedule.reportsOn(date)[task.key]
        val status = when {
            report != null -> TaskProgress.DONE
            date < today -> TaskProgress.MISSED
            date == today -> TaskProgress.TODAY
            else -> TaskProgress.PLANNED
        }
        Occurrence(task, report, status)
    })

    fun week(date: LocalDate): List<ProgressDay> = monday(date).let { start -> List(7) { day(start.plusDays(it.toLong())) } }

    fun summary(days: List<ProgressDay>): PeriodProgress =
        summarize(ProgressInterval(days.first().date, days.last().date), days.asSequence())

    private fun summarize(interval: ProgressInterval, days: Sequence<ProgressDay>): PeriodProgress {
        val occurrences = days.flatMap { it.occurrences.asSequence() }.toList()
        return PeriodProgress(interval, completionOf(occurrences), qualityOf(occurrences.mapNotNull(Occurrence::report)))
    }

    fun period(interval: ProgressInterval): PeriodProgress = summarize(
        interval, generateSequence(interval.start) { it.plusDays(1) }.takeWhile { it <= interval.end }.map(::day)
    )

    fun weeklyComparison(): PeriodComparison {
        val lastMonday = monday(today).minusWeeks(1)
        return PeriodComparison(period(weekInterval(lastMonday)), period(weekInterval(lastMonday.minusWeeks(1))))
    }

    fun monthlyComparison(): PeriodComparison {
        val lastMonth = YearMonth.from(today).minusMonths(1)
        return PeriodComparison(period(monthInterval(lastMonth)), period(monthInterval(lastMonth.minusMonths(1))))
    }

    fun exercises(days: List<ProgressDay>): List<ExerciseProgress> = days.flatMap(ProgressDay::occurrences)
        .groupBy { it.task.exercise.id }.values.map { ExerciseProgress(it.last().task.exercise, it) }
        .sortedBy { it.exercise.title }

    fun history(group: HistoryPeriod): List<PeriodProgress> {
        val start = schedule.firstDay ?: return emptyList()
        if (start > today) return emptyList()
        val intervals = when (group) {
            HistoryPeriod.WEEKS -> {
                val last = monday(today).minusWeeks(1)
                val first = maxOf(monday(start), last.minusWeeks(7))
                generateSequence(first) { it.plusWeeks(1) }.takeWhile { it <= last }.map(::weekInterval)
            }
            HistoryPeriod.MONTHS, HistoryPeriod.ALL -> {
                val last = if (group == HistoryPeriod.ALL) YearMonth.from(today) else YearMonth.from(today).minusMonths(1)
                val initial = YearMonth.from(start)
                val first = if (group == HistoryPeriod.ALL) initial else maxOf(initial, last.minusMonths(11))
                generateSequence(first) { it.plusMonths(1) }.takeWhile { it <= last }.map {
                    ProgressInterval(it.atDay(1), minOf(it.atEndOfMonth(), today))
                }
            }
        }
        return intervals.map(::period).toList()
    }
}
