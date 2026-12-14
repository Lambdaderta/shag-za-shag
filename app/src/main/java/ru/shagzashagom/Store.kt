package ru.shagzashagom

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.KeyStore
import java.time.Clock
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val retiredDemoVideo = "bf86c21c-95ed-44ef-b33c-b02fc2ae77fc.mp4"

/** Local, single-device repository. The session determines access before any patient record is read. */
open class Store internal constructor(
    context: Context,
    clock: Clock,
    databaseName: String,
    testKey: SecretKey? = null,
    adminSetupHash: String = localConfigString(context, R.string.shag_admin_setup_hash).orEmpty(),
    legacyTestFixture: Boolean = false,
) : Journal(clock, adminSetupHash, File(context.filesDir, "media"), File(context.filesDir, "library_media"),
    File(context.filesDir, "credential_docs"), MediaLimits.video(context)), Closeable {
    internal open val isOnline = false
    internal open val connectionState: kotlinx.coroutines.flow.StateFlow<String?> = MutableStateFlow(null)
    override fun onChange() { treatmentRevision.update { it + 1 } }

    constructor(context: Context) : this(context, Clock.systemDefaultZone(), "shag-local.db")

    private val app = context.applicationContext
    private val db = RecordDatabase(app, databaseName)
    private val crypto = RecordCipher("shagzashagom.$databaseName.v1", testKey)
    private val treatmentRevision = MutableStateFlow(0)
    internal val treatmentChanges = treatmentRevision.asStateFlow()

    internal val isDemo = databaseName == demoDatabaseName

    init {
        try {
            if (isDemo || legacyTestFixture) transaction {
                if (isDemo) seedDemo()
                else if (legacyTestFixture) seedLegacyFixture()
            }
            // Remove the distributed 1.4 clip only after the new references have committed.
            if (isDemo) File(libraryMediaDir, retiredDemoVideo).delete()
        } catch (error: Exception) {
            db.close()
            throw error
        }
    }

    @Synchronized
    internal fun selectDemoRole(role: Role) = transaction {
        check(isDemo) { "Быстрый вход доступен только в демоверсии." }
        val login = demoLogin(role)
        check(account(login)?.usable == true) { "Доступ для этого аккаунта приостановлен." }
        put("session", "current", "", obj("account" to login))
    }

    private fun seedDemo() {
        if (get("meta", "demo_application_seeded") == null) {
            credentialDir.mkdirs()
            val document = credentialFile("8b573745-2c43-4fa9-8b5e-d62a34187aa0.pdf")
            app.resources.openRawResource(R.raw.demo_credential).use { source ->
                document.outputStream().use { target -> source.copyTo(target) }
            }
            submitApplication(
                name = "Дарья Примерова", login = "demo.applicant", contact = "applicant@example.invalid",
                specialty = "Эрготерапевт", education = "Учебный пример сведений об образовании.",
                notes = "Вымышленная заявка для демонстрации проверки специалиста.", document = document.name,
            )
            put("meta", "demo_application_seeded", "", obj("version" to 1))
        }
        val ready = get("meta", "demo_ready")
        if (ready != null) {
            val version = ready.optInt("version", 1)
            if (version < 2) removeRetiredDemoMedia()
            if (version < 3) addDemoSurvey(DemoJournal(clock))
            return
        }
        val journal = DemoJournal(clock)
        val password = randomToken(32)
        val anna = journal.patients.first()
        writeAccount(demoLogin(Role.SPECIALIST), "Елена Морозова", Role.SPECIALIST, null, password, SpecialistStatus.ACTIVE)
        writeAccount(demoLogin(Role.ADMIN), "Редактор библиотеки", Role.ADMIN, null, password)
        writeAccount(demoLogin(Role.PATIENT), anna.name, Role.PATIENT, anna.id, password)
        writeAccount(demoLogin(Role.REPRESENTATIVE), "Ирина Лебедева", Role.REPRESENTATIVE, anna.id, password)
        for (exercise in journal.exercises) put("exercise", exercise.id, "", exercise.toJson())
        for (patient in journal.patients) {
            writePatient(patient)
            val plan = journal.plan(patient)
            put("plan", plan.id, patient.id, plan.toJson())
            for (report in journal.reports(plan)) put("report", report.key, patient.id, report.toJson())
            for (item in journal.assessments(patient)) put("assessment", item.id, patient.id, item.toJson())
        }
        for (message in journal.messages(anna)) {
            val stored = message.copy(representative = message.representative?.let(::digest))
            put("message", stored.id, anna.id, stored.toJson())
        }
        addDemoSurvey(journal)
    }

    private fun addDemoSurvey(journal: DemoJournal) {
        val sample = journal.pendingSurvey()
        // Only extend the original two survey/review pairs. Keep tester-created histories intact.
        if (list("assessment", sample.patientId).size == 4) {
            put("assessment", sample.id, sample.patientId, sample.toJson())
        }
        put("meta", "demo_ready", "", obj("version" to 3))
    }

    private fun removeRetiredDemoMedia() {
        for ((id, exercise) in records("exercise")) {
            if (exercise.optNullableString("video") == retiredDemoVideo) {
                exercise.remove("video")
                put("exercise", id, "", exercise)
            }
        }
        // Plans keep snapshots, including older versions of an exercise since edited by its owner.
        for ((id, plan) in records("plan")) {
            val snapshots = plan.items("entries").mapNotNull { it.optJSONObject("exercise") }
                .filter { it.optNullableString("video") == retiredDemoVideo }
            if (snapshots.isNotEmpty()) {
                snapshots.forEach { it.remove("video") }
                put("plan", id, plan.getString("patientId"), plan)
            }
        }
        // The first demo message in 1.4 explicitly directed Anna to the packaged video.
        val first = records("message", "demo-anna").lastOrNull() ?: return
        val original = "Анна, добавила в программу складывание полотенца. В карточке есть короткое видео."
        if (first.second.optString("role") == Role.SPECIALIST.name && first.second.optString("body") == original) {
            put("message", first.first, "demo-anna", first.second.put("body", demoWelcome))
        }
    }

    private fun seedLegacyFixture() {
        if (get("meta", "seeded") != null) return
        val demoPassword = "StepByStep!2026"
        writeAccount("specialist", "Специалист Демо", Role.SPECIALIST, null, demoPassword)
        writePatient(Patient("patient", "Анна Демо", specialistUsername = "specialist"))
        writePatient(Patient("patient2", "Иван Демо", specialistUsername = "specialist"))
        writeAccount("patient", "Анна Демо", Role.PATIENT, "patient", demoPassword)
        writeAccount("patient2", "Иван Демо", Role.PATIENT, "patient2", demoPassword)
        writeAccount("relative", "Представитель Демо", Role.REPRESENTATIVE, "patient", demoPassword)
        val sample = Exercise("demo-card", "Проверка задания", "Самообслуживание",
            "Тестовая запись для проверки расписания и отчёта.", "Откройте карточку и проверьте форму отчёта.",
            difficulty = "Тестовая карточка", notes = "Карточка не содержит лечебных назначений.", demo = true)
        put("exercise", sample.id, "", sample.toJson())
        put("meta", "seeded", "", obj("version" to 1))
    }

    protected override fun <T> transaction(work: () -> T): T {
        val connection = db.writableDatabase
        connection.beginTransaction()
        try {
            val value = work()
            connection.setTransactionSuccessful()
            return value
        } finally { connection.endTransaction() }
    }

    protected override fun put(kind: String, id: String, owner: String, data: JSONObject) {
        val values = ContentValues().apply {
            put("kind", kind)
            put("record_id", id)
            put("owner", owner)
            put("payload", crypto.encrypt(kind, id, owner, data))
        }
        val connection = db.writableDatabase
        val updated = connection.update("records", values, "kind = ? AND record_id = ?", arrayOf(kind, id))
        if (updated == 0) connection.insertOrThrow("records", null, values)
    }

    protected override fun get(kind: String, id: String): JSONObject? = db.readableDatabase.query(
        "records", arrayOf("owner", "payload"), "kind = ? AND record_id = ?", arrayOf(kind, id), null, null, null,
    ).use { cursor ->
        if (cursor.moveToFirst()) crypto.decrypt(kind, id, cursor.getString(0), cursor.getBlob(1)) else null
    }

    protected override fun records(kind: String, owner: String?, idGlob: String?): List<Pair<String, JSONObject>> = db.readableDatabase.query(
        "records", arrayOf("record_id", "owner", "payload"),
        listOfNotNull("kind = ?", owner?.let { "owner = ?" }, idGlob?.let { "record_id GLOB ?" }).joinToString(" AND "),
        listOfNotNull(kind, owner, idGlob).toTypedArray(), null, null, "sequence DESC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                add(id to crypto.decrypt(kind, id, cursor.getString(1), cursor.getBlob(2)))
            }
        }
    }

    protected override fun delete(kind: String, id: String) {
        db.writableDatabase.delete("records", "kind = ? AND record_id = ?", arrayOf(kind, id))
    }

    protected override fun deleteOwned(kind: String, owner: String) {
        db.writableDatabase.delete("records", "kind = ? AND owner = ?", arrayOf(kind, owner))
    }

    override fun close() { db.close() }
}

private class RecordDatabase(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL("""
            CREATE TABLE records (
                sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL,
                record_id TEXT NOT NULL,
                owner TEXT NOT NULL,
                payload BLOB NOT NULL,
                UNIQUE(kind, record_id)
            )
        """.trimIndent())
        database.execSQL("CREATE INDEX records_by_owner ON records(kind, owner, sequence DESC)")
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Требуется миграция базы данных. Данные сохранены.")
    }
}

private class RecordCipher(private val alias: String, testKey: SecretKey?) {
    private val key: SecretKey by lazy {
        testKey ?: synchronized(RecordCipher::class.java) {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
    }

    private fun aad(kind: String, id: String, owner: String) = "$kind\u0000$id\u0000$owner".toByteArray(Charsets.UTF_8)

    fun encrypt(kind: String, id: String, owner: String, data: JSONObject): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad(kind, id, owner))
        check(cipher.iv.size == 12)
        return byteArrayOf(1) + cipher.iv + cipher.doFinal(data.toString().toByteArray(Charsets.UTF_8))
    }

    fun decrypt(kind: String, id: String, owner: String, payload: ByteArray): JSONObject {
        check(payload.size >= 29 && payload[0] == 1.toByte()) { "Не удалось прочитать формат локальных данных." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, payload, 1, 12))
        cipher.updateAAD(aad(kind, id, owner))
        return JSONObject(cipher.doFinal(payload, 13, payload.size - 13).toString(Charsets.UTF_8))
    }
}
