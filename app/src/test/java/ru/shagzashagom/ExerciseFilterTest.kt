package ru.shagzashagom

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExerciseFilterTest {
    private val exercise = Exercise("fold", "Сложить полотенце", "Дом",
        description = "Разгладить ткань", difficulty = "Легко", equipment = "Полотенце, стол")

    @Test
    fun combinesAllFourFiltersAndFindsAnItemInTheEquipmentList() {
        val filter = ExerciseFilter(" ткань ", "дом", "легко", " СТОЛ ")
        assertTrue(filter.accepts(exercise))
        assertFalse(filter.copy(query = "кружку").accepts(exercise))
        assertFalse(filter.copy(category = "Еда").accepts(exercise))
        assertFalse(filter.copy(difficulty = "Умеренно").accepts(exercise))
        assertFalse(filter.copy(equipment = "Вилка").accepts(exercise))
    }

    @Test
    fun unfilteredLibraryIncludesOlderExercisesWithMissingFields() {
        val legacy = Exercise("old", "Знакомство", "Дом")
        assertTrue(ExerciseFilter().accepts(legacy))
        assertFalse(ExerciseFilter(equipment = "Стол").accepts(legacy))
    }
}
