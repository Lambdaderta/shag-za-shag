package ru.shagzashagom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StoreRobolectricTest {
    @Test fun freshLocalWorkspaceRequiresRegisteredAccounts() {
        val context = RuntimeEnvironment.getApplication()
        val name = "fresh-${UUID.randomUUID()}.db"
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        try {
            Store(context, Clock.systemUTC(), name, key).use { store ->
                assertThrows(IllegalStateException::class.java) { store.selectDemoRole(Role.ADMIN) }
                assertThrows(IllegalStateException::class.java) { store.login("patient", "StepByStep!2026") }
                assertNull(store.role)
                store.register("new-patient", "PatientTest!2026", "Новый пациент", Role.PATIENT, "")
                assertEquals(1, store.patients.size)
                assertTrue(store.assessments(requireNotNull(store.patientId)).isEmpty())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun localTreatmentWorkflowPersistsAndChecksRoles() {
        val context = RuntimeEnvironment.getApplication()
        val clock = Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC)
        val monday = LocalDate.now(clock)
        val databaseName = "jvm-test-${UUID.randomUUID()}.db"
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val mediaDir = File(context.filesDir, "media").apply { mkdirs() }
        val media = File(mediaDir, "${UUID.randomUUID()}.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val demoPassword = "StepByStep!2026"
        val owner = "testing-owner-code-for-persistence"
        val ownerHash = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        val credential = File(File(context.filesDir, "credential_docs").apply { mkdirs() }, "${UUID.randomUUID()}.pdf")
            .apply { writeText("Документ для теста хранилища") }
        var patient = ""
        val marker = "Конфиденциальная заметка для теста хранилища"
        val scores = (1..31).associateWith { 3 }
        val conclusion = "Заключение специалиста".padEnd(2000, 'а')
        try {
            Store(context, clock, databaseName, key, adminSetupHash = ownerHash, legacyTestFixture = true).use { store ->
                assertNull(store.role)
                val id = store.submitApplication("Специалист для проверки", "qa-specialist", "qa@example.test",
                    "Эрготерапия", "Диплом для проверки", "", credential.name)
                store.setUpAdmin("qa-admin", demoPassword, "Администратор для проверки", owner)
                store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
                store.decideApplication(id, ApplicationStatus.APPROVED, "")
                val code = store.issueSpecialistCode(id)
                store.logout()
                store.redeemSpecialistCode("qa-specialist", demoPassword, code)
                assertTrue(store.patients.isEmpty())
                store.logout()
                store.register("qa-patient", demoPassword, "Пациент для проверки", Role.PATIENT, "")
                patient = requireNotNull(store.patientId)
                assertThrows(IllegalStateException::class.java) { store.patient("patient2") }
                val eventDate = requireNotNull(parseEventDate("29022024"))
                store.savePatient(store.patient(patient).copy(age = 60, info = marker, eventDate = eventDate.toString()))
                assertThrows(IllegalStateException::class.java) {
                    store.saveAssessment(patient, scores, emptyMap(), "", false, conclusion = conclusion)
                }
                assertNull(store.chatParticipantName(patient))
                store.attachSpecialist(patient, "specialist")
                val invite = store.createRepresentativeInvite(patient)
                store.logout()
                store.register("qa-relative", demoPassword, "Представитель для проверки", Role.REPRESENTATIVE, invite)
                assertEquals(patient, store.patientId)
                assertEquals("Специалист Демо", store.chatParticipantName(patient))
                assertThrows(IllegalStateException::class.java) {
                    store.register("qa-other-relative", demoPassword, "Второй представитель", Role.REPRESENTATIVE, invite)
                }
                val prelim = store.saveAssessment(patient, scores - 31, emptyMap(), "", false, unavailable = setOf(31))
                assertNull(prelim.total)
                assertThrows(IllegalStateException::class.java) {
                    store.saveAssessment(patient, scores, emptyMap(), "", false, conclusion = conclusion)
                }
                assertThrows(IllegalStateException::class.java) {
                    store.saveAssessment(patient, scores, emptyMap(), "", true)
                }
                store.logout()

                store.login("specialist", demoPassword)
                assertThrows(IllegalArgumentException::class.java) {
                    store.saveAssessment(patient, scores, emptyMap(), "", true, prelim.id, conclusion = conclusion + "а")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    store.saveAssessment(patient, scores - 31, emptyMap(), "", true, prelim.id, conclusion = conclusion)
                }
                val assessment = store.saveAssessment(patient, scores, emptyMap(), "", true, prelim.id,
                    conclusion = "  $conclusion\n")
                assertEquals(93, assessment.total)
                assertEquals(conclusion, assessment.conclusion)
                assertEquals(prelim, store.assessments(patient).single { it.id == prelim.id })
                assertThrows(IllegalStateException::class.java) {
                    store.saveAssessment(patient, scores, emptyMap(), "", true, prelim.id, conclusion = "Повтор")
                }
                assertEquals(monday.plusDays(30), store.nextRetest(patient))
                val exercise = store.exercises().first(Exercise::demo)
                store.savePlan(patient, listOf(PlanEntry(exercise.id, setOf(1, 3), 2, 2)), monday, monday.plusDays(6))
                store.logout()

                store.login("qa-patient", demoPassword)
                assertTrue(store.tasks(patient, monday.plusDays(1)).isEmpty())
                val task = store.tasks(patient, monday).single()
                store.report(task, "Нормально", "Отчёт для проверки", media.name)
                store.report(task, "Нормально", "Повтор", media.name)
                assertEquals(1, store.history(patient).size)
                assertTrue(store.tasks(patient, monday).single().done)
                assertNull(store.history(patient).single().quality)
                assertThrows(IllegalStateException::class.java) {
                    store.reviewQuality(patient, task.key, ExerciseQuality.GOOD, "Пациент не выставляет оценку")
                }
                store.send(patient, "Сообщение для проверки")
                store.logout()

                store.login("patient2", demoPassword)
                assertThrows(IllegalStateException::class.java) { store.history(patient) }
                assertThrows(IllegalStateException::class.java) { store.mediaFile(media.name) }
                assertThrows(IllegalStateException::class.java) { store.chatParticipantName(patient) }
                assertThrows(IllegalStateException::class.java) { store.analytics(patient) }
                assertThrows(IllegalStateException::class.java) { store.patientOverviews() }
                store.logout()

                store.login("specialist", demoPassword)
                assertEquals("Пациент для проверки", store.chatParticipantName(patient))
                assertTrue(store.mediaFile(media.name).isFile)
                store.review(patient, task.key, "Просмотрено", "Отметка для проверки")
                val legacy = store.analytics(patient).let { it.summary(it.week(monday)) }.quality
                assertEquals(QualityCounts(0, 0, 0, 1), legacy)
                val before = store.treatmentChanges.value
                store.reviewQuality(patient, task.key, ExerciseQuality.GOOD, "Отметка для проверки")
                assertTrue(store.treatmentChanges.value > before)
                val overview = store.patientOverviews().first { it.patient.id == patient }
                assertEquals(QualityCounts(1, 0, 0, 0), overview.currentWeek.quality)
                assertEquals(Completion(done = 1), overview.dailyCompletion[monday])
                assertEquals(Completion(planned = 1), overview.dailyCompletion[monday.plusDays(2)])
                assertEquals(7, overview.dailyCompletion.size)
                assertEquals(overview.currentWeek.completion, overview.dailyCompletion.values.reduce(Completion::plus))
                store.readMessages(patient)
                assertNotNull(store.messages(patient).single().readAt)
                store.send(patient, "Ответ для проверки")
                store.logout()
            }

            Store(context, clock, databaseName, key).use { reopened ->
                assertNull(reopened.role)
                reopened.login("qa-patient", demoPassword)
                val records = reopened.assessments(patient)
                val original = records.single { !it.confirmed }
                assertEquals("", original.conclusion)
                assertEquals(scores - 31, original.scores)
                assertEquals(setOf(31), original.unavailable)
                val assessment = records.single { it.confirmed }
                assertEquals(original.id, assessment.sourceId)
                assertEquals(93, assessment.total)
                assertEquals("", assessment.reason)
                assertEquals(conclusion, assessment.conclusion)
                assertEquals(marker, reopened.patient(patient).info)
                assertEquals("29022024", eventDateDigits(reopened.patient(patient).eventDate))
                assertEquals("Отметка для проверки", reopened.history(patient).single().reviewNote)
                val reviewed = reopened.history(patient).single()
                assertEquals(ExerciseQuality.GOOD, reviewed.quality)
                assertEquals(clock.millis(), reviewed.qualityAt)
                assertEquals("specialist", reviewed.qualityReviewer)
                assertEquals("Специалист Демо", reviewed.qualityReviewerName)
                assertEquals("Просмотрено", reviewed.rating)
                assertEquals("Ответ для проверки", reopened.messages(patient).last().body)
                assertEquals(50, reopened.adherence(patient, monday.plusDays(6)).percent)
                reopened.attachSpecialist(patient, "qa-specialist")
                reopened.logout()
                reopened.login("specialist", demoPassword)
                assertThrows(IllegalStateException::class.java) { reopened.history(patient) }
                assertThrows(IllegalStateException::class.java) { reopened.mediaFile(media.name) }
                reopened.logout()
                reopened.login("qa-specialist", demoPassword)
                assertEquals(marker, reopened.patient(patient).info)
            }

            val rawDatabase = context.getDatabasePath(databaseName).readBytes().decodeToString()
            assertFalse(rawDatabase.contains(marker))
            assertFalse(rawDatabase.contains(conclusion))
            assertFalse(rawDatabase.contains(demoPassword))
        } finally {
            credential.delete()
            media.delete()
            context.deleteDatabase(databaseName)
        }
    }
}
