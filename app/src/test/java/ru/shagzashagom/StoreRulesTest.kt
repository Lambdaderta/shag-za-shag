package ru.shagzashagom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StoreRulesTest {
    private val monday = LocalDate.of(2026, 11, 23)
    private val sample = Exercise("one", "Sample", "Demo", demo = true)
    private val mondayEntry = PlanEntry(sample.id, setOf(1), 3, 5, exercise = sample)

    @Test fun completeRivermeadHasDocumentedRange() {
        assertEquals(31, rivermeadDefinition.total((1..31).associateWith { 1 }, emptySet()))
        assertEquals(93, rivermeadDefinition.total((1..31).associateWith { 3 }, emptySet()))
    }

    @Test fun incompleteAssessmentDoesNotHaveArtificialTotal() {
        assertNull(rivermeadDefinition.total((1..30).associateWith { 3 }, setOf(31)))
        assertNull(rivermeadDefinition.total(emptyMap(), emptySet()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unavailableAndScoredCannotOverlap() {
        rivermeadDefinition.total(mapOf(7 to 1), setOf(7))
    }

    @Test(expected = IllegalArgumentException::class)
    fun outOfRangeScoreIsRejected() {
        rivermeadDefinition.total(mapOf(7 to 4), emptySet())
    }

    @Test fun assignmentUsesIsoWeekdaysAndStableReportKey() {
        val plan = Plan("old", "p1", 1, listOf(mondayEntry), monday, monday.plusDays(6))
        val task = tasksOnDate(plan, monday, emptySet()).single()
        assertEquals(3, task.repetitions)
        assertEquals(5, task.minutes)
        assertFalse(task.done)
        assertTrue(tasksOnDate(plan, monday, setOf(task.key)).single().done)
        assertTrue(tasksOnDate(plan, monday.plusDays(1), emptySet()).isEmpty())
        assertTrue(tasksOnDate(plan, monday.plusDays(7), emptySet()).isEmpty())
    }

    @Test fun futureRevisionSwitchesOnStartAndDoesNotReviveOldPlanOnEnd() {
        val old = Plan("old", "p1", 1, listOf(mondayEntry), monday)
        val new = Plan("new", "p1", 2, listOf(mondayEntry.copy(repetitions = 6)), monday.plusDays(7), monday.plusDays(13))
        val versions = listOf(new, old)
        assertEquals(old, planForDate(versions, monday.plusDays(6)))
        assertEquals(new, planForDate(versions, monday.plusDays(7)))
        assertNull(planForDate(versions, monday.plusDays(14)))
        assertEquals(3, tasksOnDate(old, monday, emptySet()).single().repetitions)
    }
}
