package ru.shagzashagom

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class StoreDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val clock = Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC)
    private val monday = LocalDate.now(clock)
    private val demoPassword = "StepByStep!2026"
    private val allScores = (1..31).associateWith { 3 }

    @Test fun upgradeDetachesOnlyTheBundledVideoFromCatalogAndAssignedPlans() {
        val root = File(context.cacheDir, "demo-upgrade-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(root, name)
        }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val patient = demoLogin(Role.PATIENT)
        val library = File(isolated.filesDir, "library_media").apply { mkdirs() }
        val bundled = File(library, "bf86c21c-95ed-44ef-b33c-b02fc2ae77fc.mp4")
        val upload = File(library, "${UUID.randomUUID()}.mp4")
        val clipBytes = byteArrayOf(12, 23, 34)
        val photo = File(File(isolated.filesDir, "media").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")
        val photoBytes = byteArrayOf(8, 13, 21)
        try {
            val before = Store(isolated, clock, demoDatabaseName, key).use { store ->
                store.selectDemoRole(Role.ADMIN)
                val towel = store.exercises().single { it.id == "fold-towel" }
                bundled.writeBytes(byteArrayOf(1, 2, 3))
                store.saveExercise(towel.copy(video = bundled.name))
                upload.writeBytes(clipBytes)
                val custom = Exercise("custom-video", "Упражнение специалиста", towel.category, video = upload.name)
                store.saveExercise(custom)

                store.selectDemoRole(Role.SPECIALIST)
                val libraryBefore = store.exercises()
                val entries = listOf(towel.id, custom.id).map { id ->
                    val snapshot = libraryBefore.single { it.id == id }
                    PlanEntry(id, (1..7).toSet(), 2, 3, "По назначению", snapshot)
                }
                store.savePlan(patient, entries, monday)
                val plansBefore = store.plans(patient)
                assertTrue(plansBefore.any { plan -> plan.entries.any { it.exercise?.video == bundled.name } })
                assertTrue(plansBefore.any { plan -> plan.entries.any { it.exercise?.video == upload.name } })
                store.selectDemoRole(Role.PATIENT)
                photo.writeBytes(photoBytes)
                val task = store.tasks(patient, monday).single { it.exercise.id == custom.id }
                store.report(task, "Нормально", "Отчёт до обновления", photo.name)
                Triple(libraryBefore, plansBefore, store.history(patient))
            }
            val dbFile = isolated.getDatabasePath(demoDatabaseName)
            assertTrue(dbFile.isFile)
            markAsVersionOne(dbFile, key)
            val (catalog, plans, reports) = before
            fun withoutBundledClip(exercise: Exercise): Exercise =
                if (exercise.video == bundled.name) exercise.copy(video = null) else exercise
            val expectedPlans = plans.map { plan ->
                plan.copy(entries = plan.entries.map { entry -> entry.copy(exercise = entry.exercise?.let(::withoutBundledClip)) })
            }
            repeat(2) {
                Store(isolated, clock, demoDatabaseName, key).use { upgraded ->
                    upgraded.selectDemoRole(Role.SPECIALIST)
                    assertEquals(catalog.map(::withoutBundledClip), upgraded.exercises())
                    assertEquals(expectedPlans, upgraded.plans(patient))
                    assertEquals(reports, upgraded.history(patient))
                    assertFalse(bundled.exists())
                    assertArrayEquals(clipBytes, upgraded.mediaFile(upload.name).readBytes())
                    assertArrayEquals(photoBytes, upgraded.mediaFile(photo.name).readBytes())
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun markAsVersionOne(database: File, key: SecretKey) {
        // 1.4 stored the seed marker with the same authenticated payload format as patient records.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key)
            updateAAD("meta\u0000demo_ready\u0000".toByteArray(Charsets.UTF_8))
        }
        val marker = """{"version":1}""".toByteArray(Charsets.UTF_8)
        val values = ContentValues().apply { put("payload", byteArrayOf(1) + cipher.iv + cipher.doFinal(marker)) }
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            assertEquals(1, db.update("records", values, "kind = ? AND record_id = ?", arrayOf("meta", "demo_ready")))
        }
    }

    @Test fun combinedWorkflowPersistsAndRevokesAccess() {
        val name = "test-${UUID.randomUUID()}.db"
        val media = File(File(context.filesDir, "media").also { it.mkdirs() }, "${UUID.randomUUID()}.jpg")
        val credential = File(File(context.filesDir, "credential_docs").also { it.mkdirs() }, "${UUID.randomUUID()}.pdf")
            .apply { writeText("Тестовый документ") }
        val owner = "testing-owner-code-for-device"
        val ownerHash = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        val privateMarker = "Проверочная строка для контроля шифрования"
        var newcomerId = ""
        var reportKey = ""
        try {
            Store(context, clock, name, adminSetupHash = ownerHash, legacyTestFixture = true).use { store ->
                assertNull(store.role)
                val id = store.submitApplication("Специалист для проверки", "new-specialist", "qa@example.test",
                    "Эрготерапия", "Диплом для проверки", "", credential.name)
                store.setUpAdmin("owner-qa", demoPassword, "Проверочный администратор", owner)
                store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
                store.decideApplication(id, ApplicationStatus.APPROVED, "")
                val code = store.issueSpecialistCode(id)
                store.logout()
                store.redeemSpecialistCode("new-specialist", demoPassword, code)
                assertTrue(store.patients.isEmpty())
                store.logout()
                store.register("new-patient", demoPassword, "Пациент для проверки", Role.PATIENT, "")
                val patientId = requireNotNull(store.patientId)
                newcomerId = patientId
                assertEquals(1, store.patients.size)
                assertTrue(runCatching { store.patient("patient2") }.isFailure)
                store.savePatient(store.patient(patientId).copy(age = 60, info = privateMarker))
                store.attachSpecialist(patientId, "specialist")
                val invite = store.createRepresentativeInvite(patientId)
                store.logout()
                store.register("new-rep", demoPassword, "Представитель для проверки", Role.REPRESENTATIVE, invite)
                assertEquals(patientId, store.patientId)
                assertTrue(runCatching { store.createRepresentativeInvite(patientId) }.isFailure)
                assertTrue(runCatching { store.register("other-rep", demoPassword, "Второй представитель", Role.REPRESENTATIVE, invite) }.isFailure)
                store.logout()

                store.login("new-patient", demoPassword)
                val preliminary = store.saveAssessment(patientId, allScores - 31, emptyMap(), "", false, unavailable = setOf(31))
                assertNull(preliminary.total)
                assertFalse(preliminary.confirmed)
                assertTrue(runCatching { store.saveAssessment(patientId, allScores, emptyMap(), "", true) }.isFailure)
                store.logout()

                store.login("specialist", demoPassword)
                assertTrue(store.patients.any { it.id == patientId })
                assertEquals(privateMarker, store.patient(patientId).info)
                val assessment = store.saveAssessment(patientId, allScores, mapOf(1 to "Приспособление для проверки"), "", true, preliminary.id)
                assertEquals(93, assessment.total)
                val reassessment = store.saveAssessment(patientId, (1..31).associateWith { 2 }, emptyMap(), "", true)
                assertEquals(62, reassessment.total)
                assertEquals(2, store.assessments(patientId).count(Assessment::confirmed))
                assertEquals(monday.plusDays(30), store.nextRetest(patientId))
                val demo = store.exercises().first(Exercise::demo)
                store.savePlan(patientId, listOf(PlanEntry(demo.id, setOf(1, 3), 2, 2)), monday, monday.plusDays(6))
                store.logout()

                store.login("new-patient", demoPassword)
                assertTrue(store.tasks(patientId, monday.plusDays(1)).isEmpty())
                assertEquals(2, store.tasks(patientId, monday).single().repetitions)
                val task = store.tasks(patientId, monday).single()
                reportKey = task.key
                media.writeBytes(byteArrayOf(1, 2, 3))
                store.report(task, "Нормально", "Отчёт для проверки", media.name)
                store.report(task, "Нормально", "Повтор", media.name)
                assertTrue(store.tasks(patientId, monday).single().done)
                assertEquals(1, store.history(patientId).size)
                store.send(patientId, "Сообщение для проверки")
                store.logout()

                store.login("patient2", demoPassword)
                assertTrue(runCatching { store.history(patientId) }.isFailure)
                assertTrue(runCatching { store.mediaFile(media.name) }.isFailure)
                assertTrue(runCatching { store.messages(patientId) }.isFailure)
                store.logout()

                store.login("specialist", demoPassword)
                assertTrue(store.mediaFile(media.name).exists())
                store.review(patientId, task.key, "Просмотрено", "Отметка для проверки")
                store.readMessages(patientId)
                assertNotNull(store.messages(patientId).single().readAt)
                store.send(patientId, "Ответ для проверки")
                store.savePlan(patientId, listOf(PlanEntry(demo.id, setOf(1, 3), 4, 4)), monday, monday.plusDays(6))
                assertEquals(2, store.tasks(patientId, monday).single().repetitions)
                assertEquals(4, store.tasks(patientId, monday.plusDays(2)).single().repetitions)
                store.logout()
            }

            Store(context, clock, name).use { reopened ->
                assertNull(reopened.role)
                assertTrue(runCatching { reopened.login("new-patient", "Неверный пароль") }.isFailure)
                reopened.login("new-patient", demoPassword)
                assertEquals(newcomerId, reopened.patientId)
                assertEquals(privateMarker, reopened.patient(newcomerId).info)
                assertEquals(reportKey, reopened.history(newcomerId).single().key)
                assertEquals("Отметка для проверки", reopened.history(newcomerId).single().reviewNote)
                assertEquals("Ответ для проверки", reopened.messages(newcomerId).last().body)
                assertEquals(2, reopened.adherence(newcomerId, monday.plusDays(6)).assigned)
                assertEquals(50, reopened.adherence(newcomerId, monday.plusDays(6)).percent)
                reopened.attachSpecialist(newcomerId, "new-specialist")
                reopened.logout()
                reopened.login("specialist", demoPassword)
                assertTrue(runCatching { reopened.patient(newcomerId) }.isFailure)
                assertTrue(runCatching { reopened.mediaFile(media.name) }.isFailure)
                reopened.logout()
                reopened.login("new-specialist", demoPassword)
                assertEquals(newcomerId, reopened.patients.single().id)
                assertTrue(reopened.mediaFile(media.name).exists())
            }

            val content = String(context.getDatabasePath(name).readBytes(), Charsets.UTF_8)
            assertFalse(content.contains(privateMarker))
            assertFalse(content.contains(demoPassword))
        } finally {
            credential.delete()
            media.delete()
            context.deleteDatabase(name)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("shagzashagom.$name.v1")
        }
    }
}
