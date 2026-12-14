package ru.shagzashagom

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

internal fun onlineConfigured(context: Context) = !localConfigString(context, R.string.shag_server_url).isNullOrBlank()

internal fun openStore(context: Context): Store {
    if (!onlineConfigured(context)) return Store(context)
    val store = OnlineStore(context)
    return try {
        store.refresh()
        store
    } catch (e: Exception) {
        store.close()
        throw e
    }
}

private fun Conversation.json() = obj("patient" to patientId, "representative" to representative)

/**
 * Foreground reads use an immutable, account-scoped snapshot only. The request lock serializes
 * updates with polling and never blocks a Compose read on network I/O.
 */
internal class OnlineStore(context: Context, private val client: OnlineClient = OnlineClient(context)) :
    Store(context, Clock.system(ZoneId.of("Europe/Moscow")), "shag-network.db", adminSetupHash = "") {
    override val isOnline = true
    override val connectionState = MutableStateFlow<String?>(null)
    private val requestLock = Any()
    private data class Row(val id: String, val owner: String, val json: JSONObject)
    @Volatile private var snapshot: Map<String, Map<String, Row>> = emptyMap()
    @Volatile private var canInitialize = false
    private var revision: String? = null

    override fun canSetUpAdmin() = canInitialize
    override fun get(kind: String, id: String) = snapshot[kind]?.get(id)?.json
    override fun records(kind: String, owner: String?, idGlob: String?) =
        snapshot[kind]?.values.orEmpty().filter {
            (owner == null || owner == it.owner) && (idGlob == null || it.id.contains(idGlob.trim('*')))
        }.map { it.id to it.json }

    // Make any accidental future local-only write fail immediately in an online install.
    override fun <T> transaction(work: () -> T): T = error("Для этого действия требуется сервер.")
    override fun put(kind: String, id: String, owner: String, data: JSONObject): Unit = error("Запись доступна на сервере.")
    override fun delete(kind: String, id: String): Unit = error("Удаление доступно на сервере.")
    override fun deleteOwned(kind: String, owner: String): Unit = error("Удаление доступно на сервере.")

    @Synchronized private fun reset() {
        revision = null
        canInitialize = false
        snapshot = emptyMap()
        onChange()
    }

    private fun applyResponse(response: JSONObject) {
        canInitialize = response.optBoolean("canSetUpAdmin")
        if (!response.has("rows")) return
        val next = response.getString("revision")
        if (revision == next) return
        val items = response.getJSONArray("rows")
        val records = mutableMapOf<String, MutableMap<String, Row>>()
        repeat(items.length()) { i ->
            val row = items.getJSONArray(i)
            val id = row.getString(1)
            records.getOrPut(row.getString(0)) { linkedMapOf() }[id] = Row(id, row.getString(2), row.getJSONObject(3))
        }
        synchronized(this) {
            snapshot = records
            revision = next
            onChange()
        }
    }

    private fun request(action: String, args: JSONObject = JSONObject()) = synchronized(requestLock) {
        try {
            val response = client.call(action, args)
            if (action == "sync" && revision != null && !response.has("revision")) reset()
            applyResponse(response)
            connectionState.value = null
            response
        } catch (expired: SessionExpiredException) {
            reset()
            connectionState.value = expired.message
            throw expired
        } catch (failure: IOException) {
            connectionState.value = "Нет связи с сервером. Данные могут быть устаревшими."
            throw failure
        }
    }

    fun refresh() = synchronized(requestLock) {
        try {
            request("sync", obj("revision" to revision))
        } catch (_: SessionExpiredException) {
            request("sync")
        }
        Unit
    }

    private fun command(action: String, vararg args: Pair<String, Any?>) { request(action, obj(*args)) }
    override fun login(username: String, password: String, expectedRole: Role?) =
        command("login", "username" to username, "password" to password, "role" to expectedRole?.name)
    override fun register(username: String, password: String, fullName: String, role: Role, inviteCode: String) =
        command("register", "username" to username, "password" to password, "name" to fullName, "role" to role.name, "code" to inviteCode)

    override fun logout() = synchronized(requestLock) {
        try {
            client.call("logout")
        } catch (_: IOException) {
            // Local sign-out must still be possible when disconnected.
        } catch (_: SessionExpiredException) {
            // Already revoked.
        } finally {
            client.clearSession()
            reset()
            connectionState.value = null
        }
        Unit
    }

    override fun setUpAdmin(username: String, password: String, fullName: String, code: String) =
        command("setUpAdmin", "username" to username, "password" to password, "name" to fullName, "code" to code)

    override fun submitApplication(name: String, login: String, contact: String, specialty: String, education: String,
        notes: String, document: String?, previousId: String?): String {
        document?.let { client.upload(credentialFile(it), "credential") }
        return request("submitApplication", obj("name" to name, "username" to login, "contact" to contact,
            "specialty" to specialty, "education" to education, "notes" to notes, "document" to document,
            "previous" to previousId)).getString("value")
    }

    override fun applicationProgress(receipt: String): ApplicationProgress {
        val value = request("applicationProgress", obj("receipt" to receipt)).getJSONObject("value")
        return ApplicationProgress(ApplicationStatus.valueOf(value.getString("status")), value.getString("feedback"), value.getBoolean("activated"))
    }

    override fun applicationDocument(id: String): File {
        val name = applications().firstOrNull { it.id == id }?.document ?: error("Документ недоступен.")
        return credentialFile(name).also { client.download(it, "credential") }
    }

    override fun decideApplication(id: String, status: ApplicationStatus, feedback: String) =
        command("decideApplication", "id" to id, "status" to status.name, "feedback" to feedback)
    override fun issueSpecialistCode(applicationId: String): String =
        request("issueSpecialistCode", obj("id" to applicationId)).getString("value")
    override fun redeemSpecialistCode(username: String, password: String, code: String) =
        command("redeemSpecialistCode", "username" to username, "password" to password, "code" to code)
    override fun setSpecialistStatus(key: String, status: SpecialistStatus) =
        command("setSpecialistStatus", "key" to key, "status" to status.name)
    override fun createRepresentativeInvite(patientId: String): String =
        request("createRepresentativeInvite", obj("patient" to patientId)).getString("value")
    override fun attachSpecialist(patientId: String, username: String) =
        command("attachSpecialist", "patient" to patientId, "username" to username)
    override fun savePatient(p: Patient) = command("savePatient", "profile" to p.toJson())
    override fun setSpecialistNote(patientId: String, note: String) =
        command("setSpecialistNote", "patient" to patientId, "note" to note)
    override fun saveLibraryCategory(previous: String?, name: String) =
        command("saveLibraryCategory", "previous" to previous, "name" to name)
    override fun deleteLibraryCategory(name: String) = command("deleteLibraryCategory", "name" to name)

    override fun saveExercise(e: Exercise) {
        e.video?.let { name ->
            if (exercises().none { it.id == e.id && it.video == name }) {
                client.upload(checkedFile(name, libraryMediaDir), "library")
            }
        }
        command("saveExercise", "exercise" to e.toJson())
    }
    override fun deleteExercise(id: String) = command("deleteExercise", "id" to id)
    override fun savePlan(patient: String, entries: List<PlanEntry>, start: LocalDate, end: LocalDate?): Plan {
        val selected = entries.map {
            it.copy(exercise = null).toJson().put("selectedVersion", it.exercise?.version ?: it.selectedVersion)
        }
        return request("savePlan", obj("patient" to patient, "entries" to JSONArray(selected), "start" to start.toString(),
            "end" to end?.toString())).getJSONObject("value").toPlan()
    }
    override fun report(task: Task, difficulty: String, note: String, media: String?) {
        media?.let { client.upload(checkedFile(it), "report") }
        command("report", "patient" to task.patientId, "key" to task.key, "date" to task.date.toString(),
            "difficulty" to difficulty, "note" to note, "media" to media)
    }
    override fun review(patient: String, key: String, rating: String, note: String) =
        command("review", "patient" to patient, "key" to key, "rating" to rating, "note" to note)
    override fun reviewQuality(patient: String, key: String, quality: ExerciseQuality?, note: String) =
        command("reviewQuality", "patient" to patient, "key" to key, "quality" to quality?.name, "note" to note)
    override fun send(conversation: Conversation, body: String, replyTo: String?) {
        request("send", conversation.json().put("body", body).put("replyTo", replyTo))
    }
    override fun forward(source: Conversation, messageId: String, target: Conversation) {
        request("forward", source.json().put("target", target.json()).put("id", messageId))
    }
    override fun readMessages(conversation: Conversation) {
        request("readMessages", conversation.json())
    }
    override fun saveAssessment(patient: String, scores: Map<Int, Int>, aids: Map<Int, String>, reason: String,
        confirmed: Boolean, sourceId: String?, unavailable: Set<Int>, templateId: String, templateVersion: Int, conclusion: String) =
        request("saveAssessment", obj("patient" to patient, "scores" to scores.toJson(), "aids" to aids.toJson(),
            "reason" to reason, "confirmed" to confirmed, "sourceId" to sourceId, "unavailable" to JSONArray(unavailable),
            "templateId" to templateId, "templateVersion" to templateVersion, "conclusion" to conclusion)).getJSONObject("value").toAssessment()
    override fun saveRetest(patient: String, days: Int) = command("saveRetest", "patient" to patient, "days" to days)

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun videoSource(name: String): androidx.media3.exoplayer.source.MediaSource {
        val report = records("report").any { it.second.optNullableString("media") == name }
        return onlineVideoSource(client, name, if (report) "report" else "library")
    }

    override fun mediaFile(name: String): File {
        val report = records("report").any { it.second.optNullableString("media") == name }
        val file = checkedFile(name, if (report) mediaDir else libraryMediaDir)
        client.download(file, if (report) "report" else "library")
        return file
    }
}
