package ru.shagzashagom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TreatmentAnalyticsTest {
    private val movement = Exercise("movement", "Упражнение 1", "Тест")
    private val practice = Exercise("practice", "Упражнение 2", "Тест")

    @Test fun emptyScheduleHasNoRateOrFictitiousTrend() {
        val today = LocalDate.of(2025, 1, 1)
        val data = TreatmentAnalytics(TaskSchedule(emptyList(), emptyList()), today)
        assertEquals(List(7) { DayProgress.EMPTY }, data.week(today).map(ProgressDay::status))
        assertNull(data.summary(data.week(today)).completion.percent)
        assertNull(data.weeklyComparison().completionDelta)
        assertNull(data.monthlyComparison().qualityDelta)
        assertTrue(data.history(HistoryPeriod.ALL).isEmpty())
    }

    @Test fun mixedDayAndUnfinishedWeekSeparateMissedTodayAndFuture() {
        val start = LocalDate.of(2024, 12, 30)
        val plan = plan(start, movement, practice)
        val today = start.plusDays(2)
        val oneReport = report(plan, start, movement, ExerciseQuality.GOOD)
        val data = TreatmentAnalytics(TaskSchedule(listOf(plan), listOf(oneReport, oneReport)), today)
        val week = data.week(today)
        assertEquals(start, week.first().date)
        assertEquals(LocalDate.of(2025, 1, 5), week.last().date)
        assertEquals(listOf(DayProgress.PARTIAL, DayProgress.MISSED, DayProgress.TODAY) + List(4) { DayProgress.PLANNED },
            week.map(ProgressDay::status))
        assertEquals(listOf(TaskProgress.DONE, TaskProgress.MISSED), week.first().occurrences.map(Occurrence::status))
        val summary = data.summary(week)
        assertEquals(Completion(done = 1, missed = 3, today = 2, planned = 8), summary.completion)
        assertEquals(25, summary.completion.percent)
        assertEquals(QualityCounts(1, 0, 0, 0), summary.quality)
        assertNull(data.weeklyComparison().completionDelta)
    }

    @Test fun comparesLastTwoCompleteWeeksAndKeepsQualitySeparate() {
        val oldestWeek = LocalDate.of(2025, 1, 6)
        val plan = plan(oldestWeek, movement)
        val reports = listOf(
            report(plan, oldestWeek, movement, ExerciseQuality.POOR),
            report(plan, oldestWeek.plusDays(7), movement, ExerciseQuality.GOOD),
            report(plan, oldestWeek.plusDays(8), movement, ExerciseQuality.FAIR),
            report(plan, oldestWeek.plusDays(9), movement),
            report(plan, oldestWeek.plusDays(14), movement, ExerciseQuality.POOR),
        )
        val data = TreatmentAnalytics(TaskSchedule(listOf(plan), reports), oldestWeek.plusDays(15))
        val change = data.weeklyComparison()
        assertEquals(ProgressInterval(oldestWeek.plusDays(7), oldestWeek.plusDays(13)), change.recent.interval)
        assertEquals(ProgressInterval(oldestWeek, oldestWeek.plusDays(6)), change.previous.interval)
        assertEquals(43, change.recent.completion.percent)
        assertEquals(14, change.previous.completion.percent)
        assertEquals(29, change.completionDelta)
        assertEquals(50, change.qualityDelta)
        assertEquals(QualityCounts(1, 1, 0, 1), change.recent.quality)
    }

    @Test fun calendarMonthComparisonIncludesLeapDayAndSkipsCurrentMonth() {
        val start = LocalDate.of(2024, 1, 1)
        val plan = plan(start, movement)
        val dates = listOf(start, LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29), LocalDate.of(2024, 3, 1))
        val today = LocalDate.of(2024, 3, 3)
        val data = TreatmentAnalytics(TaskSchedule(listOf(plan), dates.map { report(plan, it, movement) }), today)
        val change = data.monthlyComparison()
        assertEquals(dates[2], change.recent.interval.end)
        assertEquals(29, change.recent.completion.assigned)
        assertEquals(31, change.previous.completion.assigned)
        assertEquals(4, change.completionDelta)
        assertNull(change.qualityDelta)
        assertEquals(2, data.history(HistoryPeriod.MONTHS).size)
        assertEquals(ProgressInterval(dates[3], today), data.history(HistoryPeriod.ALL).last().interval)
    }

    @Test fun revisionsPreserveHistoricalOccurrencesAndKeepLegacyRatingsUnrated() {
        val start = LocalDate.of(2025, 2, 1)
        val old = plan(start, movement)
        val revisionDate = start.plusDays(2)
        val new = plan(revisionDate, movement.copy(title = "Упражнение 1 обновлено"), practice).copy(id = "new-plan")
        val revised = report(old, revisionDate, movement).copy(rating = "Нужно обсудить")
        val original = report(old, start, movement, ExerciseQuality.GOOD)
        val data = TreatmentAnalytics(TaskSchedule(listOf(new, old), listOf(revised, original)), revisionDate.plusDays(1))
        val selected = data.day(revisionDate)
        assertEquals(2, selected.occurrences.size)
        assertEquals(listOf("old-plan", "new-plan"), selected.occurrences.map { it.task.planId })
        assertEquals(1, data.day(start.plusDays(1)).occurrences.count { it.status == TaskProgress.MISSED })
        val columns = data.exercises(listOf(data.day(start), selected))
        val tracked = columns.first { it.exercise.id == movement.id }
        assertEquals(2, tracked.reports.size)
        assertEquals(QualityCounts(1, 0, 0, 1), tracked.quality)
    }

    @Test fun missingPreviousAssignmentsOrEvaluationsLeaveDeltasBlank() {
        val start = LocalDate.of(2025, 1, 13)
        val plan = plan(start, movement)
        val data = TreatmentAnalytics(TaskSchedule(listOf(plan), listOf(report(plan, start, movement, ExerciseQuality.GOOD))),
            start.plusDays(7))
        val change = data.weeklyComparison()
        assertEquals(14, change.recent.completion.percent)
        assertNull(change.previous.completion.percent)
        assertNull(change.completionDelta)
        assertNull(change.qualityDelta)
    }

    private fun plan(start: LocalDate, vararg exercises: Exercise) =
        Plan("old-plan", "patient", 1, exercises.map { PlanEntry(it.id, (1..7).toSet(), 1, 1, exercise = it) }, start)

    private fun report(plan: Plan, date: LocalDate, exercise: Exercise, quality: ExerciseQuality? = null) =
        Report("${plan.id}/$date/${exercise.id}", plan.patientId, date, exercise.title, "Обычная", "", null, 1, quality = quality)
}
