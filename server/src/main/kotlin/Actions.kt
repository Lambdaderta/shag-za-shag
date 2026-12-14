package ru.shagzashagom

import org.json.JSONObject
import java.time.LocalDate

private fun JSONObject.conversation() = Conversation(getString("patient"), optNullableString("representative"))

private val anonymous = setOf("login", "register", "redeemSpecialistCode", "setUpAdmin", "submitApplication", "applicationProgress")

/** Explicit commands only. No client-supplied database keys, roles or totals authorize access. */
internal fun ServerJournal.handle(action: String, input: JSONObject): JSONObject = with(input) {
    if (action == "sync") return response(null, optNullableString("revision"))
    if (action in anonymous) check(role == null) { "Сначала выйдите из аккаунта." }
    else if (role == null) throw HttpFailure(401, "Войдите в аккаунт.")

    fun text(field: String) = getString(field)
    fun patientId() = text("patient")
    fun date(field: String) = LocalDate.parse(text(field))
    fun username() = text("username")
    fun password() = text("password")
    val value: Any? = when (action) {
        "login" -> login(username(), password(), optNullableString("role")?.let(Role::valueOf))
        "register" -> register(username(), password(), text("name"), Role.valueOf(text("role")), text("code"))
        "logout" -> logout()
        "setUpAdmin" -> setUpAdmin(username(), password(), text("name"), text("code"))
        "submitApplication" -> {
            val file = optNullableString("document")
            if (file != null) claimFile("credential", file)
            submitApplication(text("name"), username(), text("contact"), text("specialty"), text("education"),
                text("notes"), file, optNullableString("previous"))
        }
        "applicationProgress" -> applicationProgress(text("receipt")).let {
            obj("status" to it.status.name, "feedback" to it.feedback, "activated" to it.activated)
        }
        "decideApplication" -> decideApplication(text("id"), ApplicationStatus.valueOf(text("status")), text("feedback"))
        "issueSpecialistCode" -> issueSpecialistCode(text("id"))
        "redeemSpecialistCode" -> redeemSpecialistCode(username(), password(), text("code"))
        "setSpecialistStatus" -> setSpecialistStatus(text("key"), SpecialistStatus.valueOf(text("status")))
        "createRepresentativeInvite" -> createRepresentativeInvite(patientId())
        "attachSpecialist" -> attachSpecialist(patientId(), username())
        "savePatient" -> savePatient(getJSONObject("profile").toPatient())
        "setSpecialistNote" -> setSpecialistNote(patientId(), text("note"))
        "saveLibraryCategory" -> saveLibraryCategory(optNullableString("previous"), text("name"))
        "deleteLibraryCategory" -> deleteLibraryCategory(text("name"))
        "saveExercise" -> {
            check(role == Role.ADMIN) { "Требуются права администратора." }
            val e = getJSONObject("exercise").toExercise()
            e.video?.let { file ->
                if (exercises().none { it.id == e.id && it.video == file }) claimFile("library", file)
            }
            saveExercise(e)
        }
        "deleteExercise" -> deleteExercise(text("id"))
        "savePlan" -> savePlan(patientId(), items("entries").map {
            it.toPlanEntry().copy(exercise = null, selectedVersion = it.optNullableInt("selectedVersion"))
        }, date("start"), optNullableString("end")?.let(LocalDate::parse)).toJson()
        "report" -> {
            val task = tasks(patientId(), date("date")).firstOrNull { it.key == text("key") }
                ?: error("Задание изменилось. Откройте программу заново.")
            val file = optNullableString("media")
            if (file != null && !task.done) claimFile("report", file)
            report(task, text("difficulty"), text("note"), file)
        }
        "review" -> review(patientId(), text("key"), text("rating"), text("note"))
        "reviewQuality" -> reviewQuality(patientId(), text("key"), optNullableString("quality")?.let(ExerciseQuality::valueOf), text("note"))
        "send" -> send(conversation(), text("body"), optNullableString("replyTo"))
        "forward" -> forward(conversation(), text("id"), getJSONObject("target").conversation())
        "readMessages" -> readMessages(conversation())
        "saveAssessment" -> saveAssessment(patientId(), intMap("scores", JSONObject::getInt), intMap("aids", JSONObject::getString),
            text("reason"), getBoolean("confirmed"), optNullableString("sourceId"), intSet("unavailable"),
            text("templateId"), getInt("templateVersion"), text("conclusion")).toJson()
        "saveRetest" -> saveRetest(patientId(), getInt("days"))
        else -> throw HttpFailure(404, "Действие недоступно.")
    }
    response(value, null)
}
