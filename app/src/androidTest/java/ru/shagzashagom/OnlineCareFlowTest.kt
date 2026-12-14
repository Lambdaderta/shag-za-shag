package ru.shagzashagom

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Runs only when staging's owner code is supplied to the Android instrumentation runner. */
@RunWith(AndroidJUnit4::class)
class OnlineCareFlowTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext

    @Test fun independentClientsShareCourseMediaReportsAndChat() {
        val ownerCode = InstrumentationRegistry.getArguments().getString("testOwnerCode").orEmpty()
        assumeTrue("Staging owner code required", ownerCode.isNotBlank() && app.getString(R.string.shag_server_url).isNotBlank())
        val run = UUID.randomUUID().toString()
        val root = File(app.cacheDir, "care-flow-$run").apply { check(mkdirs()) }
        val ownerDevice = DeviceWorkspace(app, File(root, "owner"), "owner-$run")
        val therapistDevice = DeviceWorkspace(app, File(root, "therapist"), "therapist-$run")
        val patientDevice = DeviceWorkspace(app, File(root, "patient"), "patient-$run")
        val contexts = listOf(ownerDevice, therapistDevice, patientDevice)
        try {
            runBlocking(Dispatchers.IO) {
                val owner = OnlineStore(ownerDevice, client = OnlineClient(ownerDevice))
                val therapist = OnlineStore(therapistDevice, client = OnlineClient(therapistDevice))
                val patient = OnlineStore(patientDevice, client = OnlineClient(patientDevice))
                try {
                    listOf(owner, therapist, patient).forEach { it.refresh() }
                    // Enables a retry of a partial test run against the same staging database.
                    val ownerPassword = MessageDigest.getInstance("SHA-256").digest("staging.owner/$ownerCode".toByteArray())
                        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    if (owner.canSetUpAdmin()) owner.setUpAdmin("android.qa.owner", ownerPassword, "Администратор проверки", ownerCode)
                    else owner.login("android.qa.owner", ownerPassword, Role.ADMIN)
                    assertEquals(Role.ADMIN, owner.role)

                    val suffix = run.take(10)
                    val therapistLogin = "therapist.$suffix"
                    val password = UUID.randomUUID().toString()
                    val credential = attachment(therapistDevice, "credential_docs", "pdf")
                    app.resources.openRawResource(R.raw.demo_credential).use { input ->
                        credential.outputStream().use(input::copyTo)
                    }
                    val receipt = therapist.submitApplication("Тестовый эрготерапевт", therapistLogin, "qa@example.invalid",
                        "Эрготерапия", "Учебный документ", "", credential.name)
                    owner.refresh()
                    assertEquals(ApplicationStatus.PENDING, owner.applications().single { it.id == receipt }.status)
                    assertArrayEquals(credential.readBytes(), owner.applicationDocument(receipt).readBytes())
                    owner.decideApplication(receipt, ApplicationStatus.APPROVED, "")
                    therapist.redeemSpecialistCode(therapistLogin, password, owner.issueSpecialistCode(receipt))
                    assertEquals(Role.SPECIALIST, therapist.role)

                    val clip = attachment(ownerDevice, "library_media", "mp4")
                    instrumentation.context.assets.open("playback-check.mp4").use { input ->
                        clip.outputStream().use(input::copyTo)
                    }
                    val category = "Проверка $suffix"
                    owner.saveLibraryCategory(null, category)
                    val exercise = Exercise(UUID.randomUUID().toString(), "Видеоинструкция", category, video = clip.name)
                    owner.saveExercise(exercise)
                    patient.register("patient.$suffix", password, "Тестовый пациент", Role.PATIENT, "")
                    val id = requireNotNull(patient.patientId)
                    patient.attachSpecialist(id, therapistLogin)
                    patient.savePatient(patient.patient(id).copy(age = 42))
                    val scores = (1..31).associateWith { 3 }
                    val initial = patient.saveAssessment(id, scores, emptyMap(), "", false)
                    therapist.refresh()
                    assertEquals(id, therapist.patients.single { it.id == id }.id)
                    val verified = therapist.saveAssessment(id, scores, emptyMap(), "", true, sourceId = initial.id)
                    assertTrue(verified.total != null)
                    val today = LocalDate.now(ZoneId.of("Europe/Moscow"))
                    val plan = therapist.savePlan(id, listOf(PlanEntry(exercise.id, setOf(today.dayOfWeek.value), 3, 5, "Тест назначения")), today)
                    patient.refresh()
                    val task = patient.tasks(id, today).single { it.planId == plan.id }
                    assertEquals(3, task.repetitions)
                    assertEquals(clip.name, task.exercise.video)
                    assertRendersFrame { setMediaSource(patient.videoSource(clip.name)) }
                    assertFalse(File(File(patientDevice.filesDir, "library_media"), clip.name).exists())
                    OnlineClient(patientDevice).openVideoRange(clip.name, "library", 64, 32).use { range ->
                        assertEquals(32L, range.length)
                        assertArrayEquals(clip.readBytes().copyOfRange(64, 96), range.input.readBytes())
                    }
                    val received = patient.mediaFile(requireNotNull(task.exercise.video))
                    assertNotEquals(clip.canonicalPath, received.canonicalPath)
                    assertArrayEquals(clip.readBytes(), received.readBytes())
                    assertRendersFrame { setMediaItem(MediaItem.fromUri(Uri.fromFile(received))) }

                    val reportFile = attachment(patientDevice, "media", "mp4")
                    clip.copyTo(reportFile)
                    patient.report(task, "Нормально", "Отчёт проверки", reportFile.name)
                    therapist.refresh()
                    val report = therapist.history(id).single { it.key == task.key }
                    assertEquals("Отчёт проверки", report.note)
                    assertArrayEquals(reportFile.readBytes(), therapist.mediaFile(requireNotNull(report.media)).readBytes())
                    therapist.reviewQuality(id, task.key, ExerciseQuality.GOOD, "Отчёт просмотрен")
                    patient.refresh()
                    assertEquals(ExerciseQuality.GOOD, patient.history(id).single { it.key == task.key }.quality)
                    // A guessed filename and an existing local cache must still be authorized by the server.
                    val unauthorizedFile = File(ownerDevice.cacheDir, reportFile.name).apply { writeBytes(byteArrayOf(1)) }
                    val denied = runCatching { OnlineClient(ownerDevice).download(unauthorizedFile, "report") }.exceptionOrNull()
                    assertTrue(denied is OnlineApiException && denied.status in listOf(403, 404))

                    val conversation = Conversation(id)
                    patient.send(conversation, "Отчёт отправлен")
                    therapist.refresh()
                    val first = therapist.messages(conversation).single { it.body == "Отчёт отправлен" }
                    therapist.send(conversation, "Отчёт получен", first.id)
                    patient.refresh()
                    val reply = patient.messages(conversation).single { it.body == "Отчёт получен" }
                    assertEquals(first.id, reply.replyTo)
                    assertEquals(Role.SPECIALIST, reply.role)
                    patient.logout()
                    assertFalse(OnlineClient(patientDevice).signedIn)
                } finally {
                    for (store in listOf(owner, therapist, patient)) {
                        runCatching { if (store.role != null) store.logout() }
                        store.close()
                    }
                }
            }
        } finally {
            contexts.forEach { it.clearPreferences() }
            root.deleteRecursively()
        }
    }

    private fun attachment(context: Context, folder: String, extension: String): File =
        File(File(context.filesDir, folder).apply { mkdirs() }, "${UUID.randomUUID()}.$extension")

    private fun assertRendersFrame(load: ExoPlayer.() -> Unit) {
        val rendered = CountDownLatch(1)
        val playbackError = AtomicReference<PlaybackException?>()
        lateinit var texture: SurfaceTexture
        lateinit var surface: Surface
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            texture = SurfaceTexture(false)
            surface = Surface(texture)
            player = ExoPlayer.Builder(app).build().apply {
                setVideoSurface(surface)
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { rendered.countDown() }
                    override fun onPlayerError(error: PlaybackException) {
                        playbackError.set(error)
                        rendered.countDown()
                    }
                })
                load()
                prepare()
                play()
            }
        }
        try {
            assertTrue("Timed out waiting for a decoded video frame", rendered.await(30, TimeUnit.SECONDS))
            assertNull(playbackError.get())
        } finally {
            instrumentation.runOnMainSync { player.release(); surface.release(); texture.release() }
        }
    }

    private class DeviceWorkspace(base: Context, private val root: File, private val prefix: String) : ContextWrapper(base) {
        private val preferenceNames = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val isolated = "$prefix.$name"
            preferenceNames += isolated
            return baseContext.getSharedPreferences(isolated, mode)
        }
        fun clearPreferences() { preferenceNames.forEach { baseContext.deleteSharedPreferences(it) } }
    }
}
