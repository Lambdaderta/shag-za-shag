package ru.shagzashagom

import java.time.Clock
import java.time.LocalDate
import java.util.UUID

internal const val demoDatabaseName = "shag-demo.db"
internal const val demoWelcome = "Анна, добавила в программу складывание полотенца. Инструкция есть в карточке упражнения."

internal fun demoLogin(role: Role) = when (role) {
    Role.PATIENT -> "demo-anna"
    Role.SPECIALIST -> "demo-therapist"
    Role.REPRESENTATIVE -> "demo-relative"
    Role.ADMIN -> "demo-editor"
}

// Fictional records are generated once, relative to the first visit on this device.
internal class DemoJournal(private val clock: Clock) {
    val today: LocalDate = LocalDate.now(clock)
    val patients = listOf(
        Patient("demo-anna", "Анна Лебедева", 64, info = "Хочет снова самостоятельно накрывать на стол.",
            specialistUsername = demoLogin(Role.SPECIALIST)),
        Patient("demo-pavel", "Павел Орлов", 58, info = "Ведёт дневник занятий вместе с семьёй.",
            specialistUsername = demoLogin(Role.SPECIALIST))
    )
    val exercises = listOf(
        Exercise("fold-towel", "Сложить полотенце", "Уход за домом",
            "Сложите небольшое полотенце пополам на столе.",
            "Разложите полотенце на столе.\nСовместите два коротких края.\nРазгладьте складку ладонью.",
            "Полотенце, стол", "Легко", minutes = 3),
        Exercise("set-table", "Накрыть на одного", "Еда",
            "Разложите приборы для одного человека.",
            "Поставьте тарелку перед собой.\nПоложите слева вилку, справа ложку.\nПоставьте рядом пустой стакан.",
            "Тарелка, вилка, ложка, стакан", "Умеренно", minutes = 4),
        Exercise("sort-socks", "Подобрать пары носков", "Одевание",
            "Найдите пары среди нескольких носков.",
            "Разложите носки перед собой.\nСравните цвет и рисунок.\nСложите каждую пару рядом.",
            "Три пары носков", "Легко", minutes = 2)
    )

    private fun time(day: LocalDate, hour: Int = 10) =
        day.atTime(hour, 0).atZone(clock.zone).toInstant().toEpochMilli()

    fun plan(patient: Patient): Plan {
        val start = today.withDayOfMonth(1).minusMonths(2)
        val selected = if (patient == patients.first()) exercises else exercises.takeLast(2)
        return Plan("course-${patient.id}", patient.id, time(start), selected.map { exercise ->
            PlanEntry(exercise.id, if (exercise.id == "sort-socks") setOf(1, 3, 5) else (1..7).toSet(),
                exercise.repetitions, exercise.minutes, exercise = exercise)
        }, start)
    }

    fun reports(plan: Plan): Sequence<Report> = sequence {
        val earlyPeriod = today.withDayOfMonth(1).minusMonths(1)
        val lastCompleteWeek = monday(today).minusWeeks(1)
        val comparisonWeek = lastCompleteWeek.minusWeeks(1)
        var day = plan.start
        while (day <= today) {
            val age = today.toEpochDay() - day.toEpochDay()
            for ((index, task) in tasksOnDate(plan, day, emptySet()).withIndex()) {
                // Leave the first exercise ready to start when the client opens the journal.
                if (age == 0L && (index != 1 || plan.patientId != patients.first().id)) continue
                val phase = day.toEpochDay() + index + plan.patientId.length
                val skipEvery = when {
                    day >= lastCompleteWeek -> 9
                    day >= comparisonWeek -> 3
                    day < earlyPeriod -> 3
                    else -> 6
                }
                if (age > 0 && phase % skipEvery == 0L) continue
                val quality = when {
                    age < 1 || (age == 1L && index == 0) -> null
                    phase % 11 == 0L -> ExerciseQuality.POOR
                    phase % 4 == 0L -> ExerciseQuality.FAIR
                    else -> ExerciseQuality.GOOD
                }
                val note = when {
                    age <= 1 && task.exercise.id == "set-table" -> "Удалось разложить приборы без подсказки."
                    quality == ExerciseQuality.POOR -> "Сегодня понадобилась помощь."
                    else -> ""
                }
                val timestamp = minOf(time(day, 9 + index), clock.millis())
                yield(Report(task.key, plan.patientId, day, task.exercise.title,
                    if (quality == ExerciseQuality.POOR) "Тяжело" else "Нормально", note, null, timestamp,
                    quality = quality, reviewedAt = quality?.let { time(day, 17) },
                    qualityAt = quality?.let { time(day, 17) }, qualityReviewer = quality?.let { demoLogin(Role.SPECIALIST) },
                    qualityReviewerName = quality?.let { "Елена Морозова" }))
            }
            day = day.plusDays(1)
        }
    }

    fun assessments(patient: Patient): List<Assessment> = listOf(37L, 7L).flatMap { age ->
        val day = today.minusDays(age)
        val scores = (1..31).associateWith { if (it <= (if (age == 37L) 10 else 17)) 3 else 2 }
        val survey = Assessment(UUID.randomUUID().toString(), patient.id, scores, emptyMap(), "",
            false, time(day), null)
        listOf(survey, survey.copy(id = UUID.randomUUID().toString(), confirmed = true, role = Role.SPECIALIST,
            createdAt = time(day, 15), reviewedAt = time(day, 15), total = rivermeadDefinition.total(scores, emptySet()), sourceId = survey.id))
    }

    fun pendingSurvey(): Assessment {
        val answers = (1..31).associateWith { if (it <= 18) 3 else 2 } - 5
        return Assessment(
            id = "demo-anna-pending-survey", patientId = patients.first().id,
            scores = answers + (4 to 1), aids = mapOf(2 to "Электрическая зубная щётка"),
            reason = "", confirmed = false, createdAt = clock.millis(), total = null, unavailable = setOf(5),
        )
    }

    fun messages(patient: Patient): List<ChatMessage> {
        val date = today.minusDays(1)
        return listOf(
            ChatMessage(UUID.randomUUID().toString(), patient.id, Role.SPECIALIST,
                demoWelcome, time(date, 11)),
            ChatMessage(UUID.randomUUID().toString(), patient.id, Role.PATIENT,
                "Спасибо, нашла его в заданиях на сегодня.", time(date, 12)),
            ChatMessage(UUID.randomUUID().toString(), patient.id, Role.REPRESENTATIVE,
                "Завтра помогу Анне снять отчёт.", time(date, 14), representative = demoLogin(Role.REPRESENTATIVE))
        )
    }
}
