package ru.shagzashagom

import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AdministrationWorkflowTest {
    private val demoPassword = "StepByStep!2026"
    private val ownerCode = "only-in-the-integration-test-123"
    private val ownerHash = MessageDigest.getInstance("SHA-256").digest(ownerCode.toByteArray())
        .joinToString("") { "%02x".format(it) }

    @Test
    fun approvalAndCodes() = withStore { store, clock, diploma, _ ->
        assertThrows(IllegalStateException::class.java) { store.login("specialist", demoPassword, Role.SPECIALIST) }
        assertThrows(IllegalStateException::class.java) {
            store.register("unverified", demoPassword, "Тестовый специалист", Role.SPECIALIST, "")
        }
        assertThrows(IllegalStateException::class.java) {
            store.setUpAdmin("owner", demoPassword, "Администратор", "wrong-test-only-owner-code")
        }
        val receipt = store.submitApplication("Тестовый специалист", "qa-approved", "qa@example.test", "Эрготерапия", "Диплом", "", diploma.name)
        assertEquals(ApplicationStatus.PENDING, store.applicationProgress(receipt).status)
        assertThrows(IllegalStateException::class.java) { store.applications() }
        store.setUpAdmin("owner", demoPassword, "Администратор", ownerCode)
        assertFalse(store.canSetUpAdmin())
        assertThrows(IllegalStateException::class.java) { store.setUpAdmin("other", demoPassword, "Другой администратор", ownerCode) }
        assertThrows(IllegalStateException::class.java) { store.patient("patient") }
        assertThrows(IllegalStateException::class.java) { store.messages("patient") }
        assertEquals(diploma, store.applicationDocument(receipt))
        assertThrows(IllegalStateException::class.java) { store.issueSpecialistCode(receipt) }
        store.decideApplication(receipt, ApplicationStatus.MORE_INFORMATION, "Добавьте сведения об образовании.")
        assertEquals(ApplicationStatus.MORE_INFORMATION, store.applicationProgress(receipt).status)
        store.submitApplication("Тестовый специалист", "qa-approved", "qa@example.test", "Эрготерапия", "Диплом и год", "", null, receipt)
        store.decideApplication(receipt, ApplicationStatus.APPROVED, "")
        val expired = store.issueSpecialistCode(receipt)
        clock.current = clock.current.plus(Duration.ofHours(49))
        store.logout()
        assertThrows(IllegalStateException::class.java) { store.redeemSpecialistCode("qa-approved", demoPassword, expired) }
        assertThrows(IllegalStateException::class.java) { store.login("owner", demoPassword, Role.PATIENT) }
        store.login("owner", demoPassword, Role.ADMIN)
        val replaced = store.issueSpecialistCode(receipt)
        val current = store.issueSpecialistCode(receipt)
        store.logout()
        assertThrows(IllegalStateException::class.java) { store.redeemSpecialistCode("qa-approved", demoPassword, replaced) }
        assertThrows(IllegalStateException::class.java) { store.redeemSpecialistCode("wrong-login", demoPassword, current) }
        store.redeemSpecialistCode("qa-approved", demoPassword, current)
        assertEquals(Role.SPECIALIST, store.role)
        assertTrue(store.applicationProgress(receipt).activated)
        assertThrows(IllegalStateException::class.java) { store.redeemSpecialistCode("qa-approved", demoPassword, current) }
        assertThrows(IllegalStateException::class.java) { store.applicationDocument(receipt) }
        store.logout()
        store.login("owner", demoPassword, Role.ADMIN)
        val account = store.specialistAccounts().first { it.login == "qa-approved" }
        store.setSpecialistStatus(account.key, SpecialistStatus.SUSPENDED)
        assertTrue(store.administrativeHistory().size >= 7)
        store.logout()
        assertThrows(IllegalStateException::class.java) { store.login("qa-approved", demoPassword, Role.SPECIALIST) }
    }

    @Test
    fun libraryAndChatRights() = withStore { store, clock, _, video ->
        store.setUpAdmin("owner", demoPassword, "Администратор", ownerCode)
        store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
        store.saveLibraryCategory(null, "Проверочная категория")
        val authored = Exercise("test-material", "Тестовая инструкция", "Проверочная категория",
            steps = "Откройте тестовый материал.", video = video.name, publication = Publication.DRAFT)
        store.saveExercise(authored)
        store.logout()
        store.login("specialist", demoPassword)
        assertFalse(store.exercises().any { it.id == authored.id })
        assertThrows(IllegalStateException::class.java) { store.saveExercise(authored) }
        store.logout()
        store.login("owner", demoPassword, Role.ADMIN)
        store.saveExercise(store.exercises().first { it.id == authored.id }.copy(publication = Publication.PUBLISHED))
        store.logout()
        store.login("patient", demoPassword)
        store.savePatient(store.patient("patient").copy(age = 45))
        val preliminary = store.saveAssessment("patient", (1..31).associateWith { 3 }, emptyMap(), "", false)
        assertNull(preliminary.total)
        val patientChat = Conversation("patient")
        store.send(patientChat, "Текст для ответа")
        val source = store.messages(patientChat).single()
        store.logout()
        store.login("specialist", demoPassword)
        val today = LocalDate.now(clock)
        store.savePlan("patient", listOf(PlanEntry(authored.id, setOf(today.dayOfWeek.value), 1, 1)), today)
        val repChat = store.chatContacts("patient").first { it.conversation.representative != null }.conversation
        store.send(patientChat, "Ответ специалиста", source.id)
        assertEquals(source.id, store.messages(patientChat).last().replyTo)
        store.forward(patientChat, source.id, repChat)
        assertTrue(store.messages(repChat).single().forwarded)
        assertThrows(IllegalStateException::class.java) { store.send(repChat, "Чужая цитата", source.id) }
        assertThrows(IllegalStateException::class.java) { store.forward(patientChat, source.id, Conversation("patient2")) }
        store.logout()
        store.login("relative", demoPassword, Role.REPRESENTATIVE)
        assertEquals("Текст для ответа", store.messages(repChat).single().body)
        assertThrows(IllegalStateException::class.java) { store.messages(patientChat) }
        store.send(repChat, "Ответ представителя")
        store.logout()
        store.login("owner", demoPassword, Role.ADMIN)
        store.saveLibraryCategory("Проверочная категория", "Новое название")
        assertThrows(IllegalStateException::class.java) { store.deleteLibraryCategory("Новое название") }
        store.deleteExercise(authored.id)
        store.deleteLibraryCategory("Новое название")
        assertThrows(IllegalStateException::class.java) { store.mediaFile(video.name) }
        store.logout()
        store.login("patient", demoPassword, Role.PATIENT)
        assertFalse(store.exercises().any { it.id == authored.id })
        assertEquals("Проверочная категория", store.tasks("patient", today).single().exercise.category)
        assertEquals(video, store.mediaFile(video.name))
        assertThrows(IllegalStateException::class.java) { store.messages(repChat) }
        assertEquals(2, store.messages(patientChat).size)
    }

    @Test
    fun videoOnlyDraftCanBePublishedAndReplacedWithoutChangingAssignedDose() = withStore { store, clock, _, video ->
        val replacement = fixture(RuntimeEnvironment.getApplication().filesDir, "library_media", "mov")
        try {
            store.setUpAdmin("owner", demoPassword, "Администратор", ownerCode)
            store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
            store.saveLibraryCategory(null, "Видео")
            val draft = Exercise("video-only", "Инструкция", "Видео", video = video.name, publication = Publication.DRAFT)
            store.saveExercise(draft)
            store.logout()
            store.login("patient", demoPassword)
            assertFalse(store.exercises().any { it.id == draft.id })
            store.savePatient(store.patient("patient").copy(age = 45))
            store.saveAssessment("patient", (1..31).associateWith { 3 }, emptyMap(), "", false)
            store.logout()
            store.login("owner", demoPassword, Role.ADMIN)
            store.saveExercise(draft.copy(publication = Publication.PUBLISHED))
            store.logout()
            store.login("specialist", demoPassword)
            val today = LocalDate.now(clock)
            val schedule = PlanEntry(draft.id, setOf(1, 3, 5), 7, 12, "Инструкция специалиста")
            val assigned = store.savePlan("patient", listOf(schedule), today)
            val original = assigned.entries.single()
            assertEquals(video.name, original.exercise?.video)
            store.logout()
            store.login("owner", demoPassword, Role.ADMIN)
            val current = store.exercises().single { it.id == draft.id }
            val missing = current.copy(video = "${UUID.randomUUID()}.mp4")
            assertThrows(IllegalArgumentException::class.java) { store.saveExercise(missing) }
            assertEquals(current, store.exercises().single { it.id == draft.id })
            store.saveExercise(current.copy(video = replacement.name))
            store.logout()
            store.login("patient", demoPassword)
            assertEquals(video.name, store.tasks("patient", today).single().exercise.video)
            assertEquals(replacement.name, store.exercises().single { it.id == draft.id }.video)
            store.logout()
            store.login("specialist", demoPassword)
            clock.current = clock.current.plusSeconds(1)
            val latest = store.exercises().single { it.id == draft.id }
            val updated = store.savePlan("patient", listOf(original.copy(exercise = latest, selectedVersion = null)), today)
            assertEquals(schedule.copy(exercise = latest), updated.entries.single())
            assertEquals(original, store.plans("patient").single { it.id == assigned.id }.entries.single())
            store.logout()
            store.login("patient", demoPassword)
            assertEquals(replacement.name, store.tasks("patient", today).single().exercise.video)
            assertEquals(replacement, store.mediaFile(replacement.name))
            assertEquals(video, store.mediaFile(video.name))
        } finally {
            replacement.delete()
        }
    }

    @Test
    fun photoSizeLimitIsEnforcedForPublishedInstructionsAndReports() = withStore { store, clock, _, _ ->
        val root = RuntimeEnvironment.getApplication().filesDir
        val instruction = fixture(root, "library_media", "png")
        val report = fixture(root, "media", "jpg")
        // Sparse files exercise the persisted size checks without allocating half a gigabyte.
        fun resize(file: File, bytes: Long) = RandomAccessFile(file, "rw").use { it.setLength(bytes) }
        try {
            store.setUpAdmin("owner", demoPassword, "Администратор", ownerCode)
            store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
            store.saveLibraryCategory(null, "Фото")
            val exercise = Exercise("photo-limit", "Упражнение", "Фото", video = instruction.name)
            resize(instruction, MediaLimits.image + 1)
            assertThrows(IllegalArgumentException::class.java) { store.saveExercise(exercise) }
            resize(instruction, MediaLimits.image)
            store.saveExercise(exercise)
            store.logout()
            store.login("specialist", demoPassword)
            val today = LocalDate.now(clock)
            store.savePlan("patient", listOf(PlanEntry(exercise.id, setOf(today.dayOfWeek.value), 1, 1)), today)
            store.logout()
            store.login("patient", demoPassword)
            store.savePatient(store.patient("patient").copy(age = 45))
            store.saveAssessment("patient", (1..31).associateWith { 3 }, emptyMap(), "", false)
            val task = store.tasks("patient", today).single()
            resize(report, MediaLimits.image + 1)
            assertThrows(IllegalArgumentException::class.java) { store.report(task, "Легко", "", report.name) }
            resize(report, MediaLimits.image)
            store.report(task, "Легко", "", report.name)
            assertEquals(report, store.mediaFile(report.name))
        } finally {
            instruction.delete()
            report.delete()
        }
    }

    @Test
    fun patientCanOpenPhotoPublishedByAdministrator() = withStore { store, _, _, video ->
        val context = RuntimeEnvironment.getApplication()
        val picked = File.createTempFile("picked-instruction-", ".png", context.cacheDir)
        val photo = File(video.parentFile, "${UUID.randomUUID()}.png")
        try {
            val png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNoaGgAAAMEAYFL09IQAAAAAElFTkSuQmCC"
            )
            picked.writeBytes(png)
            runBlocking { copyLocalFile(context, Uri.fromFile(picked), photo, MediaLimits.image) }
            store.setUpAdmin("owner", demoPassword, "Администратор", ownerCode)
            store.saveLibraryCategory(null, "Проверочная категория")
            val exercise = Exercise("photo-instruction", "Упражнение с фото", "Проверочная категория", video = photo.name)
            store.saveExercise(exercise)
            store.logout()
            store.login("patient", demoPassword, Role.PATIENT)
            val published = store.exercises().single { it.id == exercise.id }
            val attachment = store.mediaFile(requireNotNull(published.video))
            assertEquals(png.size.toLong(), attachment.length())
            assertArrayEquals(png, attachment.readBytes())
        } finally {
            picked.delete()
            photo.delete()
        }
    }

    private fun withStore(test: (Store, MutableClock, File, File) -> Unit) {
        val context = RuntimeEnvironment.getApplication()
        val clock = MutableClock(Instant.parse("2026-11-23T10:00:00Z"))
        val database = "admin-test-${UUID.randomUUID()}.db"
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val diploma = fixture(context.filesDir, "credential_docs", "pdf")
        val video = fixture(context.filesDir, "library_media", "mp4")
        try {
            Store(context, clock, database, key, ownerHash, legacyTestFixture = true).use { test(it, clock, diploma, video) }
        } finally {
            diploma.delete()
            video.delete()
            context.deleteDatabase(database)
        }
    }

    private fun fixture(root: File, folder: String, extension: String) =
        File(File(root, folder).apply { mkdirs() }, "${UUID.randomUUID()}.$extension").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(current, zone)
        override fun instant(): Instant = current
    }
}
