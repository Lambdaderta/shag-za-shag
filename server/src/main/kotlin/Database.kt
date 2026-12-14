package ru.shagzashagom

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.time.Clock
import java.time.ZoneId
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun Connection.execute(sql: String, vararg values: Any): Int =
    prepareStatement(sql).use { statement ->
        values.forEachIndexed { i, v -> statement.setObject(i + 1, v) }
        statement.executeUpdate()
    }

internal fun <T> Connection.select(sql: String, vararg values: Any, read: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        values.forEachIndexed { i, v -> statement.setObject(i + 1, v) }
        statement.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
    }

internal class Database(val home: File) {
    private val db = DriverManager.getConnection("jdbc:sqlite:" + File(home, "journal.db").absolutePath)
    private val ownerHash = File(home, "owner.sha256").readText().trim().also { require(it.matches(Regex("[a-f0-9]{64}"))) }
    val key = SecretKeySpec(File(home, "key").readBytes().also { require(it.size == 32) }, "AES")

    init {
        db.createStatement().use {
            it.execute("PRAGMA journal_mode=WAL")
            it.execute("PRAGMA synchronous=FULL")
            it.execute("""CREATE TABLE IF NOT EXISTS records(seq INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL, id TEXT NOT NULL, owner TEXT NOT NULL, payload BLOB NOT NULL, UNIQUE(kind,id))""")
            it.execute("CREATE INDEX IF NOT EXISTS by_owner ON records(kind,owner,seq)")
            it.execute("""CREATE TABLE IF NOT EXISTS sessions(token TEXT PRIMARY KEY, login TEXT NOT NULL,
                role TEXT NOT NULL, patient TEXT NOT NULL, expires INTEGER NOT NULL, revision TEXT NOT NULL)""")
            it.execute("CREATE INDEX IF NOT EXISTS by_login ON sessions(login)")
            it.execute("""CREATE TABLE IF NOT EXISTS uploads(name TEXT PRIMARY KEY, area TEXT NOT NULL,
                actor TEXT NOT NULL, expires INTEGER NOT NULL)""")
            it.execute("DELETE FROM sessions WHERE expires <= " + System.currentTimeMillis())
        }
        db.autoCommit = false
    }

    // Each request has an independent identity. No network or file transfer holds this lock.
    @Synchronized fun <T> request(token: String?, work: ServerJournal.() -> T): T {
        try {
            val journal = ServerJournal(db, this, ownerHash, token)
            val result = journal.work()
            db.commit()
            return result
        } catch (t: Throwable) {
            db.rollback()
            throw t
        }
    }
}

internal class ServerJournal(
    private val db: Connection, private val database: Database, hash: String, private val token: String?,
) : Journal(Clock.system(ZoneId.of("Europe/Moscow")), hash, File(database.home, "report"),
    File(database.home, "library"), File(database.home, "credential"), 1024L * 1024 * 1024) {

    private var loginId: String? = null
    private var revision = ""
    private val next = UUID.randomUUID().toString()
    private val tokenKey = token?.let(::digest).orEmpty()

    init {
        if (token != null) {
            val found = db.select("SELECT login,revision FROM sessions WHERE token=? AND expires>?", tokenKey, clock.millis()) {
                it.getString(1) to it.getString(2)
            }.singleOrNull() ?: expired()
            loginId = found.first
            revision = found.second
            if (role == null) expired()
        }
    }

    private fun expired(): Nothing = throw HttpFailure(401, "Сеанс завершён. Войдите снова.")
    override fun <T> transaction(work: () -> T) = work()

    private fun crypt(kind: String, id: String, owner: String, data: ByteArray, encrypt: Boolean): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (encrypt) cipher.init(Cipher.ENCRYPT_MODE, database.key)
        else cipher.init(Cipher.DECRYPT_MODE, database.key, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD("$kind\u0000$id\u0000$owner".toByteArray())
        return if (encrypt) cipher.iv + cipher.doFinal(data) else cipher.doFinal(data, 12, data.size - 12)
    }

    private fun row(kind: String, rs: ResultSet): Pair<String, JSONObject> {
        val id = rs.getString(1)
        val data = crypt(kind, id, rs.getString(2), rs.getBytes(3), false)
        return id to JSONObject(data.toString(Charsets.UTF_8))
    }

    // Chats belong to a specific therapist link. A successor must not see the former therapist's messages.
    private fun therapist(patient: String) = get("patient", patient)?.optNullableString("specialistUsername")
    private fun currentThread(message: JSONObject) = message.getString("therapist") == therapist(message.getString("patientId"))

    override fun get(kind: String, id: String): JSONObject? {
        if (kind == "session") return loginId?.let { obj("account" to it) }
        return db.select("SELECT id,owner,payload FROM records WHERE kind=? AND id=?", kind, id) {
            row(kind, it).second
        }.singleOrNull()?.takeIf { kind != "message" || currentThread(it) }
    }

    override fun records(kind: String, owner: String?, idGlob: String?): List<Pair<String, JSONObject>> {
        val filter = listOfNotNull("kind=?", owner?.let { "owner=?" }, idGlob?.let { "id GLOB ?" }).joinToString(" AND ")
        val rows = db.select("SELECT id,owner,payload FROM records WHERE $filter ORDER BY seq DESC",
            *listOfNotNull(kind, owner, idGlob).toTypedArray()) { row(kind, it) }
        if (kind != "message") return rows
        val linked = owner?.let(::therapist) ?: return emptyList()
        return rows.filter { it.second.getString("therapist") == linked }
    }

    override fun put(kind: String, id: String, owner: String, data: JSONObject) {
        if (kind == "session") {
            loginId = data.getString("account")
            return
        }
        if (kind == "message") data.put("therapist", requireNotNull(therapist(owner)))
        if (kind == "patient") therapist(id)?.let { previous ->
            invalidateLogin(previous)
            if (previous != data.optNullableString("specialistUsername")) data.put("specialistNote", "")
        }
        val payload = crypt(kind, id, owner, data.toString().toByteArray(), true)
        db.execute("""INSERT INTO records(kind,id,owner,payload) VALUES(?,?,?,?)
            ON CONFLICT(kind,id) DO UPDATE SET owner=excluded.owner,payload=excluded.payload""", kind, id, owner, payload)
        when (kind) {
            "account" -> {
                val accountId = data.getString("login")
                if (data.getString("role") == "SPECIALIST") {
                    if (data.specialistStatus() != SpecialistStatus.ACTIVE) db.execute("DELETE FROM sessions WHERE login=?", accountId)
                    db.execute("UPDATE sessions SET revision=?", next)
                }
                data.optNullableString("patient")?.let(::invalidatePatient)
            }
            "patient", "plan", "report", "assessment", "message" -> invalidatePatient(owner)
            "exercise" -> db.execute("UPDATE sessions SET revision=?", next)
            "specialist_application", "library_category", "admin_action" ->
                db.execute("UPDATE sessions SET revision=? WHERE role='ADMIN'", next)
        }
    }

    private fun invalidateLogin(id: String) { db.execute("UPDATE sessions SET revision=? WHERE login=?", next, id) }
    private fun invalidatePatient(id: String) {
        db.execute("UPDATE sessions SET revision=? WHERE patient=?", next, id)
        therapist(id)?.let(::invalidateLogin)
    }

    override fun delete(kind: String, id: String) {
        if (kind == "session") {
            db.execute("DELETE FROM sessions WHERE token=?", tokenKey)
            loginId = null
            return
        }
        db.execute("DELETE FROM records WHERE kind=? AND id=?", kind, id)
        if (kind == "exercise") db.execute("UPDATE sessions SET revision=?", next)
    }

    override fun deleteOwned(kind: String, owner: String) {
        db.execute("DELETE FROM records WHERE kind=? AND owner=?", kind, owner)
    }

    fun response(value: Any?, knownRevision: String?): JSONObject {
        val result = obj("canSetUpAdmin" to canSetUpAdmin())
        if (value != Unit && value != null) result.put("value", value)
        if (loginId == null) return result
        val user = requireSession()
        if (token == null) {
            val fresh = randomToken(32)
            db.execute("DELETE FROM sessions WHERE expires<=?", clock.millis())
            db.execute("INSERT INTO sessions VALUES(?,?,?,?,?,?)", digest(fresh), user.id, user.role.name,
                user.patient.orEmpty(), clock.millis() + 30L * 86_400_000, next)
            result.put("session", fresh)
            revision = next
        } else if (knownRevision != revision) {
            revision = db.select("SELECT revision FROM sessions WHERE token=?", tokenKey) { it.getString(1) }.single()
        }
        result.put("revision", revision)
        if (revision == knownRevision) return result
        val rows = JSONArray()
        fun add(kind: String, id: String, owner: String, payload: JSONObject) {
            rows.put(JSONArray().put(kind).put(id).put(owner).put(payload))
        }
        fun includeAccount(key: String, account: JSONObject, withLogin: Boolean = false) {
            add("account", key, "", obj("role" to account.getString("role"), "name" to account.getString("name"),
                "status" to account.optString("status"), "patient" to account.optNullableString("patient"),
                "login" to if (withLogin) account.getString("login") else null))
        }
        add("session", "current", "", obj("account" to user.id))
        includeAccount(digest(user.id), get("account", digest(user.id))!!, true)
        for (e in exercises()) add("exercise", e.id, "", e.toJson())
        if (user.role == Role.ADMIN) {
            for (kind in listOf("admin_action", "specialist_application", "library_category")) {
                for ((key, data) in records(kind)) add(kind, key, "", data)
            }
            for ((key, a) in records("account")) if (a.getString("role") == "SPECIALIST") includeAccount(key, a, true)
        } else {
            val visible = patients.associateBy { it.id }
            if (user.role == Role.SPECIALIST) {
                for ((key, a) in records("account")) {
                    if (a.getString("role") == "REPRESENTATIVE" && a.optNullableString("patient") in visible) includeAccount(key, a)
                }
            }
            for ((id, profile) in visible) {
                val view = if (user.role == Role.SPECIALIST) profile else profile.copy(specialistNote = "")
                add("patient", id, id, view.toJson())
                if (user.role != Role.SPECIALIST) profile.specialistUsername?.let { username ->
                    val key = digest(username)
                    get("account", key)?.let { includeAccount(key, it, true) }
                }
                for (kind in listOf("report", "plan", "assessment")) {
                    for ((key, data) in records(kind, id)) add(kind, key, id, data)
                }
                val rep = ownConversation(id).representative
                for ((key, data) in records("message", id)) {
                    if (user.role == Role.SPECIALIST || data.optNullableString("representative") == rep)
                        add("message", key, id, data.toMessage().toJson())
                }
            }
        }
        return result.put("rows", rows)
    }

    fun fileForWrite(area: String, name: String): File {
        val file = when (area) {
            "credential" -> credentialFile(name)
            "library" -> {
                check(role == Role.ADMIN) { "Загружать инструкции может только администратор." }
                checkedFile(name, libraryMediaDir)
            }
            "report" -> {
                check(role == Role.PATIENT || role == Role.REPRESENTATIVE) { "Отчёт доступен только пациенту или представителю." }
                checkedFile(name)
            }
            else -> throw HttpFailure(404, "Файл недоступен.")
        }
        return file
    }

    fun fileForRead(area: String, name: String): File {
        requireSession()
        if (area == "credential") {
            val application = applications().firstOrNull { it.document == name } ?: error("Документ недоступен.")
            return applicationDocument(application.id)
        }
        return mediaFile(name).also { check(it.parentFile.name == area) { "Файл недоступен." } }
    }

    fun saveUpload(temp: File, area: String, name: String) {
        val dest = fileForWrite(area, name)
        val actor = loginId.orEmpty()
        val previous = db.select("SELECT area,actor FROM uploads WHERE name=?", name) { it.getString(1) to it.getString(2) }.firstOrNull()
        check(previous == null || (previous.first == area && previous.second == actor)) { "Выберите файл ещё раз." }
        if (previous == null) {
            db.execute("INSERT INTO uploads VALUES(?,?,?,?)", name, area, actor, clock.millis() + 86_400_000L)
            java.nio.file.Files.move(temp.toPath(), dest.toPath())
        }
    }

    fun claimFile(area: String, name: String) {
        fileForWrite(area, name)
        val rows = db.execute("UPDATE uploads SET expires=0 WHERE name=? AND area=? AND actor=? AND expires>?",
            name, area, loginId.orEmpty(), clock.millis())
        check(rows == 1) { "Выберите файл ещё раз." }
    }

    fun collectExpiredFiles() {
        for ((name, area) in db.select("SELECT name,area FROM uploads WHERE expires>0 AND expires<=?", clock.millis()) {
            it.getString(1) to it.getString(2)
        }) {
            val file = File(File(database.home, area), name)
            if (!file.exists() || file.delete()) db.execute("DELETE FROM uploads WHERE name=?", name)
        }
    }
}
