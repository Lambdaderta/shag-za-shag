package ru.shagzashagom

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.LocalDate
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal const val maxImageSize = 512L * 1024 * 1024
internal val videoExtensions = setOf("mp4", "webm", "3gp", "mkv", "mov")
internal val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif")
internal fun sizeLabel(bytes: Long): String = when {
    bytes % (1024L * 1024 * 1024) == 0L && bytes >= 1024L * 1024 * 1024 -> "${bytes / (1024L * 1024 * 1024)} ГБ"
    bytes >= 1024L * 1024 -> "${bytes / (1024L * 1024)} МБ"
    bytes >= 1024L -> "${bytes / 1024L} КБ"
    else -> "$bytes Б"
}

enum class Role { PATIENT, REPRESENTATIVE, SPECIALIST, ADMIN }

data class Patient(
    val id: String, val name: String, val age: Int? = null, val diagnosis: String = "",
    val eventDate: String = "", val contraindications: String = "", val info: String = "",
    val retestDays: Int = 30, val specialistNote: String = "", val specialistUsername: String? = null,
)

data class Exercise(
    val id: String, val title: String, val category: String, val description: String = "",
    val steps: String = "", val equipment: String = "", val difficulty: String = "",
    val minutes: Int = 1, val repetitions: Int = 1, val notes: String = "",
    val video: String? = null, val demo: Boolean = false,
    val publication: Publication = Publication.PUBLISHED, val version: Int = 1,
)

data class PlanEntry(
    val exerciseId: String, val days: Set<Int>, val repetitions: Int, val minutes: Int,
    val instructions: String = "", val exercise: Exercise? = null,
    val selectedVersion: Int? = null,
)

data class Plan(
    val id: String, val patientId: String, val createdAt: Long, val entries: List<PlanEntry>,
    val start: LocalDate, val end: LocalDate? = null,
)

data class Task(
    val key: String, val patientId: String, val date: LocalDate, val exercise: Exercise,
    val repetitions: Int, val minutes: Int, val instructions: String, val done: Boolean,
    val planId: String,
)

data class Report(
    val key: String, val patientId: String, val date: LocalDate, val exerciseTitle: String,
    val difficulty: String, val note: String, val media: String?, val createdAt: Long,
    val rating: String = "", val reviewNote: String = "", val reviewedAt: Long? = null,
    val quality: ExerciseQuality? = null, val qualityAt: Long? = null,
    val qualityReviewer: String? = null, val qualityReviewerName: String? = null,
)

data class ChatMessage(
    val id: String, val patientId: String, val role: Role, val body: String,
    val createdAt: Long, val readAt: Long? = null,
    val representative: String? = null, val replyTo: String? = null, val forwarded: Boolean = false,
)

data class Assessment(
    val id: String, val patientId: String, val scores: Map<Int, Int>, val aids: Map<Int, String>,
    val reason: String, val confirmed: Boolean, val createdAt: Long, val total: Int?,
    val reviewedAt: Long? = null, val sourceId: String? = null, val role: Role = Role.PATIENT,
    val templateId: String = "rivermead-adl", val templateVersion: Int = 1,
    val unavailable: Set<Int> = emptySet(),
    val conclusion: String = "",
)

data class Adherence(val assigned: Int, val completed: Int, val percent: Int?)

/** Test specification and scoring are independent of the database and of the UI. */
internal class ScaleDefinition(
    val id: String,
    val version: Int,
    private val optionsByItem: Map<Int, Set<Int>>,
    private val completedScore: (Map<Int, Int>) -> Int,
) {
    val items: Set<Int> get() = optionsByItem.keys

    fun total(responses: Map<Int, Int>, unavailable: Set<Int>): Int? {
        require(responses.all { (item, value) -> value in optionsByItem[item].orEmpty() }) { "Проверьте баллы шкалы." }
        require(unavailable.all { it in items } && unavailable.none(responses::containsKey)) { "Некорректные пропуски." }
        return if (responses.keys == items) completedScore(responses) else null
    }
}

internal val rivermeadDefinition = ScaleDefinition("rivermead-adl", 1, (1..31).associateWith { setOf(1, 2, 3) }) {
    answers -> answers.values.sum()
}
private val scaleDefinitions = listOf(rivermeadDefinition).associateBy { it.id to it.version }

internal fun planForDate(plans: List<Plan>, date: LocalDate): Plan? = plans
    .firstOrNull { it.start <= date }
    ?.takeIf { it.end == null || date <= it.end }

internal fun tasksOnDate(plan: Plan?, date: LocalDate, reports: Set<String>): List<Task> {
    if (plan == null || date < plan.start || plan.end?.let { date > it } == true) return emptyList()
    return plan.entries.mapNotNull { entry ->
        val exercise = entry.exercise ?: return@mapNotNull null
        if (date.dayOfWeek.value !in entry.days) return@mapNotNull null
        val key = "${plan.id}/${date}/${entry.exerciseId}"
        Task(key, plan.patientId, date, exercise, entry.repetitions, entry.minutes,
            entry.instructions, key in reports, plan.id)
    }
}

/** Shared authorization and clinical rules. Only the server writes the online journal. */
abstract class Journal(
    protected val clock: Clock,
    protected val adminSetupHash: String,
    protected val mediaDir: File,
    protected val libraryMediaDir: File,
    protected val credentialDir: File,
    protected val videoLimit: Long,
) {
    private val random = SecureRandom()
    protected abstract fun <T> transaction(work: () -> T): T
    protected abstract fun put(kind: String, id: String, owner: String, data: JSONObject)
    protected abstract fun get(kind: String, id: String): JSONObject?
    protected abstract fun records(kind: String, owner: String? = null, idGlob: String? = null): List<Pair<String, JSONObject>>
    protected abstract fun delete(kind: String, id: String)
    protected abstract fun deleteOwned(kind: String, owner: String)
    protected fun list(kind: String, owner: String? = null) = records(kind, owner).map { it.second }
    protected open fun onChange() {}
    private fun <T> treatmentChange(work: () -> T): T = transaction(work).also { onChange() }

    protected data class Account(
        val id: String, val role: Role, val patient: String?, val salt: ByteArray,
        val hash: ByteArray, val status: SpecialistStatus,
    ) {
        val usable get() = role != Role.SPECIALIST || status == SpecialistStatus.ACTIVE
    }
    private val session: Account?
        get() = get("session", "current")?.optNullableString("account")?.let(::account)?.takeIf(Account::usable)

    val role get() = session?.role
    val patientId get() = session?.patient

    protected fun requireSession(): Account = session ?: error("Войдите в аккаунт.")

    private fun requirePatient(id: String, vararg roles: Role): Patient {
        val signedIn = requireSession()
        check(roles.isEmpty() || signedIn.role in roles) { "Действие недоступно для вашей роли." }
        val record = get("patient", id)?.toPatient() ?: error("Карточка пациента недоступна.")
        check(when (signedIn.role) {
            Role.SPECIALIST -> record.specialistUsername == signedIn.id
            Role.PATIENT, Role.REPRESENTATIVE -> signedIn.patient == id
            Role.ADMIN -> false
        }) { "Карточка пациента недоступна." }
        return record
    }

    private fun normalize(username: String) = username.trim().lowercase(Locale.ROOT)
    private fun now() = clock.millis()
    protected fun today() = LocalDate.now(clock)

    @Synchronized
    open fun login(username: String, password: String, expectedRole: Role? = null) = transaction {
        require(username.length <= 64 && password.length <= 128) { "Проверьте логин и пароль." }
        val result = account(normalize(username))
        val salt = result?.salt ?: ByteArray(16)
        val matches = MessageDigest.isEqual(passwordHash(password, salt), result?.hash ?: ByteArray(32))
        check(result != null && matches) { "Проверьте логин и пароль." }
        check(expectedRole == null || result.role == expectedRole) { "Выберите экран входа для вашего аккаунта." }
        check(result.usable) { "Доступ специалиста закрыт до подтверждения администратором." }
        put("session", "current", "", obj("account" to result.id))
    }

    private fun registrationLogin(username: String): String {
        val id = normalize(username)
        require(id.matches(Regex("[a-z0-9_.-]{3,64}"))) { "Логин — 3–64 символа: латиница, цифры, точка, дефис или подчёркивание." }
        return id
    }

    private fun checkCredentials(password: String, name: String) {
        require(password.length in 8..128) { "Пароль должен содержать от 8 до 128 символов." }
        require(name.length in 2..120) { "Укажите имя (2–120 символов)." }
    }

    @Synchronized
    open fun register(username: String, password: String, fullName: String, role: Role, inviteCode: String) = transaction {
        val id = registrationLogin(username)
        val name = fullName.trim()
        checkCredentials(password, name)
        check(role == Role.PATIENT || role == Role.REPRESENTATIVE) { "Для этого аккаунта требуется отдельный допуск." }
        check(account(id) == null) { "Этот логин уже занят." }
        val patient = when (role) {
            Role.PATIENT -> UUID.randomUUID().toString().also { writePatient(Patient(it, name)) }
            Role.REPRESENTATIVE -> {
                val code = digest(normalizeInvite(inviteCode))
                val invite = get("invite", code) ?: error("Код приглашения недействителен.")
                check(now() < invite.getLong("expires")) { "Срок действия приглашения истёк." }
                delete("invite", code)
                invite.getString("patient")
            }
            Role.SPECIALIST, Role.ADMIN -> error("Саморегистрация недоступна.")
        }
        writeAccount(id, name, role, patient, password)
        put("session", "current", "", obj("account" to id))
    }

    @Synchronized
    open fun logout() { delete("session", "current") }

    private fun requireAdmin(): Account = requireSession().also {
        check(it.role == Role.ADMIN) { "Действие доступно только администратору." }
    }

    @Synchronized
    open fun canSetUpAdmin(): Boolean = adminSetupHash.isNotBlank() && get("meta", "admin_created") == null

    @Synchronized
    open fun setUpAdmin(username: String, password: String, fullName: String, code: String) = transaction {
        check(canSetUpAdmin()) { "Настройка администратора недоступна." }
        val id = registrationLogin(username)
        val name = fullName.trim()
        checkCredentials(password, name)
        require(code.trim().length in 24..128) { "Проверьте код владельца." }
        val hash = MessageDigest.getInstance("SHA-256").digest(code.trim().toByteArray(Charsets.UTF_8))
        val expected = adminSetupHash.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        check(MessageDigest.isEqual(hash, expected)) { "Проверьте код владельца." }
        check(account(id) == null) { "Этот логин уже занят." }
        writeAccount(id, name, Role.ADMIN, null, password)
        put("meta", "admin_created", "", obj("configured" to true))
        put("session", "current", "", obj("account" to id))
        audit("Создан первый аккаунт администратора")
    }

    @Synchronized
    open fun submitApplication(
        name: String, login: String, contact: String, specialty: String, education: String,
        notes: String, document: String?, previousId: String? = null,
    ): String = transaction {
        val normalized = registrationLogin(login)
        require(name.trim().length in 2..120 && contact.trim().length in 3..300 &&
            specialty.trim().length in 2..200 && education.trim().length in 2..3000) {
            "Укажите ФИО, контакт, специальность и образование."
        }
        checkText(notes)
        check(account(normalized)?.let { it.role != Role.SPECIALIST || it.status != SpecialistStatus.PENDING } != true) {
            "Этот логин уже занят. По вопросам доступа обратитесь к администратору."
        }
        val previous = previousId?.let(::findApplication)
        if (previous != null) check(previous.status == ApplicationStatus.MORE_INFORMATION && previous.login == normalized) {
            "Дополнить можно только заявку с запросом дополнительных сведений и исходным логином."
        }
        check(list("specialist_application").map(JSONObject::toSpecialistApplication).none {
            it.login == normalized && it.id != previous?.id && it.status != ApplicationStatus.REJECTED
        }) { "Заявка для этого логина уже существует." }
        val attached = document ?: previous?.document ?: error("Приложите подтверждающий документ.")
        check(credentialFile(attached).isFile) { "Приложите подтверждающий документ." }
        val id = previous?.id ?: randomToken(24)
        put("specialist_application", id, "", SpecialistApplication(
            id, name.trim(), normalized, contact.trim(), specialty.trim(), education.trim(), notes.trim(), attached
        ).toJson())
        id
    }

    @Synchronized
    open fun applicationProgress(receipt: String): ApplicationProgress = findApplication(receipt).let {
        ApplicationProgress(it.status, it.feedback, it.activated)
    }

    @Synchronized
    fun applications(): List<SpecialistApplication> {
        requireAdmin()
        return list("specialist_application").map(JSONObject::toSpecialistApplication)
    }

    @Synchronized
    internal open fun applicationDocument(id: String): File {
        requireAdmin()
        return credentialFile(findApplication(id).document).also { check(it.isFile) { "Документ недоступен." } }
    }

    protected fun credentialFile(name: String): File {
        require(name.matches(Regex("[0-9a-f-]{36}\\.(pdf|jpg|png|webp)"))) { "Недопустимое имя документа." }
        UUID.fromString(name.substringBefore('.'))
        return File(credentialDir, name)
    }

    protected fun findApplication(id: String): SpecialistApplication {
        check(id.trim().matches(Regex("[A-Za-z0-9_-]{32}"))) { "Проверьте номер заявки." }
        return get("specialist_application", id.trim())?.toSpecialistApplication() ?: error("Заявка не найдена.")
    }

    @Synchronized
    open fun decideApplication(id: String, status: ApplicationStatus, feedback: String) = transaction {
        requireAdmin()
        val application = findApplication(id)
        check(!application.activated && status != ApplicationStatus.PENDING) { "Решение для этой заявки недоступно." }
        require(status != ApplicationStatus.MORE_INFORMATION || feedback.isNotBlank()) { "Укажите, какие сведения нужны." }
        checkText(feedback)
        deleteOwned("specialist_code", id)
        put("specialist_application", id, "", application.copy(status = status, feedback = feedback.trim(), codeExpires = null).toJson())
        audit("Заявка ${id.takeLast(8)} · ${status.label}")
    }

    @Synchronized
    open fun issueSpecialistCode(applicationId: String): String = transaction {
        requireAdmin()
        val application = findApplication(applicationId)
        check(application.status == ApplicationStatus.APPROVED && !application.activated) { "Код выдаётся по одобренной заявке." }
        deleteOwned("specialist_code", application.id)
        val code = randomToken(24)
        val expires = now() + 48L * 60 * 60 * 1000
        put("specialist_code", digest(code), application.id, obj("application" to application.id, "expires" to expires))
        put("specialist_application", application.id, "", application.copy(codeExpires = expires).toJson())
        audit("Выдан код по заявке ${application.id.takeLast(8)}")
        code
    }

    @Synchronized
    open fun redeemSpecialistCode(username: String, password: String, code: String) = transaction {
        val id = registrationLogin(username)
        val normalizedCode = code.trim()
        check(normalizedCode.matches(Regex("[A-Za-z0-9_-]{32}"))) { "Код регистрации недействителен." }
        val key = digest(normalizedCode)
        check(get("used_specialist_code", key) == null) { "Этот код уже использован." }
        val stored = get("specialist_code", key) ?: error("Код недействителен или заменён администратором.")
        check(now() < stored.getLong("expires")) { "Срок действия кода истёк. Запросите новый код." }
        val application = findApplication(stored.getString("application"))
        check(application.status == ApplicationStatus.APPROVED && !application.activated && application.login == id) {
            "Код не подходит для указанного логина."
        }
        checkCredentials(password, application.name)
        val existing = account(id)
        if (existing != null) {
            check(existing.role == Role.SPECIALIST && existing.status == SpecialistStatus.PENDING &&
                MessageDigest.isEqual(passwordHash(password, existing.salt), existing.hash)) {
                "Введите действующий пароль существующего аккаунта."
            }
            val data = requireNotNull(get("account", digest(id))).put("status", SpecialistStatus.ACTIVE.name).put("login", id)
            put("account", digest(id), "", data)
        } else writeAccount(id, application.name, Role.SPECIALIST, null, password, SpecialistStatus.ACTIVE)
        put("used_specialist_code", key, "", obj("used" to now()))
        delete("specialist_code", key)
        put("specialist_application", application.id, "", application.copy(activated = true).toJson())
        appendAudit(id, "Активирован аккаунт по заявке ${application.id.takeLast(8)}")
        put("session", "current", "", obj("account" to id))
    }

    @Synchronized
    fun specialistAccounts(): List<SpecialistAccount> {
        requireAdmin()
        return records("account").filter { (_, record) -> record.getString("role") == Role.SPECIALIST.name }
            .map { (key, record) -> SpecialistAccount(key, record.optNullableString("login"), record.getString("name"), record.specialistStatus()) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    @Synchronized
    fun specialistByLogin(username: String): SpecialistAccount? {
        requireAdmin()
        val login = registrationLogin(username)
        val key = digest(login)
        val record = get("account", key)?.takeIf { it.optString("role") == Role.SPECIALIST.name } ?: return null
        return SpecialistAccount(key, login, record.getString("name"), record.specialistStatus())
    }

    @Synchronized
    open fun setSpecialistStatus(key: String, status: SpecialistStatus) = transaction {
        requireAdmin()
        val data = get("account", key) ?: error("Аккаунт недоступен.")
        check(data.getString("role") == Role.SPECIALIST.name) { "Аккаунт недоступен." }
        if (data.specialistStatus() != status) {
            val login = data.optNullableString("login")
            put("account", key, "", data.put("status", status.name))
            audit("Статус специалиста ${login ?: key.take(8)} · ${status.label}")
        }
    }

    @Synchronized
    fun administrativeHistory(): List<AdminAction> {
        requireAdmin()
        return list("admin_action").map { AdminAction(it.getString("id"), it.getString("actor"), it.getString("text"), it.getLong("timestamp")) }
    }

    private fun audit(text: String) = appendAudit(requireAdmin().id, text)
    private fun appendAudit(actor: String, text: String) {
        val id = UUID.randomUUID().toString()
        put("admin_action", id, "", obj("id" to id, "actor" to actor, "text" to text, "timestamp" to now()))
    }

    protected fun randomToken(bytes: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

    @Synchronized
    open fun createRepresentativeInvite(patientId: String): String = transaction {
        requirePatient(patientId, Role.PATIENT)
        deleteOwned("invite", patientId)
        val code = randomToken(12)
        put("invite", digest(code), patientId, obj("patient" to patientId, "expires" to (now() + 30 * 60 * 1000)))
        code
    }

    private fun normalizeInvite(code: String): String = code.trim().also {
        require(it.matches(Regex("[A-Za-z0-9_-]{16}"))) { "Проверьте код приглашения." }
    }

    @Synchronized
    open fun attachSpecialist(patientId: String, username: String) = treatmentChange {
        val patient = requirePatient(patientId, Role.PATIENT)
        val id = normalize(username)
        if (id.isNotBlank()) {
            check(account(id)?.let { it.role == Role.SPECIALIST && it.usable } == true) { "Активный специалист с таким логином не найден." }
        }
        writePatient(patient.copy(specialistUsername = id.ifBlank { null }))
    }

    val patients: List<Patient>
        @Synchronized get() {
            val who = requireSession()
            check(who.role != Role.ADMIN) { "Карточки пациентов недоступны администратору." }
            if (who.role != Role.SPECIALIST) return listOf(requirePatient(requireNotNull(who.patient)))
            return list("patient").map(JSONObject::toPatient).filter { it.specialistUsername == who.id }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        }

    @Synchronized
    fun patient(id: String): Patient = requirePatient(id)

    @Synchronized
    open fun savePatient(p: Patient) = transaction {
        val old = requirePatient(p.id, Role.PATIENT, Role.REPRESENTATIVE)
        require(p.name.trim().length in 2..120 && p.age != null && p.age in 0..125) { "Проверьте имя и возраст пациента." }
        require(p.eventDate.isBlank() || runCatching { LocalDate.parse(p.eventDate) <= today() }.getOrDefault(false)) {
            "Проверьте дату события. Она должна быть не позже сегодняшнего дня."
        }
        checkText(p.diagnosis, p.contraindications, p.info)
        writePatient(p.copy(name = p.name.trim(), retestDays = old.retestDays, specialistNote = old.specialistNote,
            specialistUsername = old.specialistUsername))
    }

    @Synchronized
    open fun setSpecialistNote(patientId: String, note: String) = transaction {
        val old = requirePatient(patientId, Role.SPECIALIST)
        checkText(note)
        writePatient(old.copy(specialistNote = note.trim()))
    }

    @Synchronized
    fun exercises(): List<Exercise> {
        val user = requireSession()
        return catalogExercises().filter { user.role == Role.ADMIN || it.publication == Publication.PUBLISHED }
    }

    private fun catalogExercises() = list("exercise").map(JSONObject::toExercise).sortedBy { it.title.lowercase(Locale.ROOT) }

    @Synchronized
    fun libraryCategories(): List<String> {
        requireAdmin()
        return categoryNames()
    }

    private fun categoryNames(): List<String> =
        (list("library_category").map { it.getString("name") } + catalogExercises().map { it.category })
            .distinctBy { it.lowercase(Locale.ROOT) }.sortedBy { it.lowercase(Locale.ROOT) }

    @Synchronized
    open fun saveLibraryCategory(previous: String?, name: String) = transaction {
        requireAdmin()
        val value = name.trim()
        require(value.length in 1..100 && !value.equals("Все", true)) { "Укажите название категории до 100 символов." }
        check(categoryNames().none { it.equals(value, ignoreCase = true) && it != previous }) { "Категория с таким названием уже есть." }
        if (previous != null && previous != value) {
            check(previous in categoryNames()) { "Категория недоступна." }
            delete("library_category", digest(previous))
            catalogExercises().filter { it.category == previous }.forEach {
                put("exercise", it.id, "", it.copy(category = value, version = it.version + 1).toJson())
            }
        }
        put("library_category", digest(value), "", obj("name" to value))
        audit(if (previous == null) "Добавлена категория «$value»" else "Категория «$previous» изменена на «$value»")
    }

    @Synchronized
    open fun deleteLibraryCategory(name: String) = transaction {
        requireAdmin()
        check(catalogExercises().none { it.category == name }) { "Сначала перенесите упражнения в другую категорию." }
        check(get("library_category", digest(name)) != null) { "Категория недоступна." }
        delete("library_category", digest(name))
        audit("Удалена категория «$name»")
    }

    @Synchronized
    open fun saveExercise(e: Exercise) = transaction {
        requireAdmin()
        require(e.id.isNotBlank() && e.id.length <= 100 && e.title.isNotBlank() && e.category.isNotBlank()) {
            "Заполните название и категорию упражнения."
        }
        require(e.title.length <= 150 && e.category.length <= 100 && e.minutes in 1..300 && e.repetitions in 1..1000) {
            "Проверьте название, продолжительность и число повторений."
        }
        check(e.category in categoryNames()) { "Выберите категорию из списка." }
        val previous = get("exercise", e.id)?.toExercise()
        if (previous != null) check(previous.version == e.version) { "Материал обновился. Откройте его заново." }
        checkText(e.description, e.steps, e.equipment, e.notes, e.difficulty)
        e.video?.let { name ->
            val library = checkedFile(name, libraryMediaDir)
            val file = if (previous?.video == name && !library.isFile) checkedFile(name) else library
            validateAttachment(file)
        }
        val revision = e.copy(version = (previous?.version ?: 0) + 1, demo = previous?.demo ?: false)
        put("exercise", revision.id, "", revision.toJson())
        audit("Упражнение «${revision.title}» · ${revision.publication.label}, версия ${revision.version}")
    }

    @Synchronized
    open fun deleteExercise(id: String) = transaction {
        requireAdmin()
        val exercise = get("exercise", id)?.toExercise() ?: error("Упражнение недоступно.")
        delete("exercise", id)
        audit("Удалено упражнение «${exercise.title}»")
    }

    private fun storedPlans(patient: String) = list("plan", patient).map(JSONObject::toPlan)

    @Synchronized
    fun plans(patient: String): List<Plan> {
        requirePatient(patient)
        return storedPlans(patient)
    }

    @Synchronized
    open fun savePlan(patient: String, entries: List<PlanEntry>, start: LocalDate = today(), end: LocalDate? = null): Plan = treatmentChange {
        requirePatient(patient, Role.SPECIALIST)
        require(start >= today() && (end == null || end >= start)) { "Проверьте даты программы." }
        require(entries.size in 1..100 && entries.map(PlanEntry::exerciseId).distinct().size == entries.size) {
            "Добавьте от 1 до 100 разных упражнений."
        }
        val revisions = storedPlans(patient)
        val snapshots = exercises().associateBy { it.id }
        val validated = entries.map { entry ->
            require(entry.days.isNotEmpty() && entry.days.all { it in 1..7 } && entry.repetitions in 1..1000 && entry.minutes in 1..300) {
                "Проверьте дни, продолжительность и число повторений."
            }
            checkText(entry.instructions)
            val prior = revisions.firstOrNull()?.entries?.firstOrNull { it.exerciseId == entry.exerciseId }?.exercise
            val version = entry.exercise?.version ?: entry.selectedVersion
            val source = listOfNotNull(prior, snapshots[entry.exerciseId]).firstOrNull { version == null || it.version == version }
                ?: error("Версия упражнения больше не доступна. Откройте актуальную библиотеку.")
            entry.copy(exercise = source, selectedVersion = null)
        }
        revisions.firstOrNull()?.takeIf { it.start == start && it.end == end && it.entries == validated }
            ?: Plan(UUID.randomUUID().toString(), patient, now(), validated, start, end).also {
                put("plan", it.id, patient, it.toJson())
            }
    }

    private fun storedReports(id: String) = list("report", id).map(JSONObject::toReport).sortedByDescending(Report::createdAt)

    fun tasks(patient: String, date: LocalDate): List<Task> =
        scheduledDay(patient, date).occurrences.map(Occurrence::task)

    @Synchronized
    internal fun scheduledDay(patient: String, date: LocalDate): ProgressDay {
        val profile = requirePatient(patient)
        if (role != Role.SPECIALIST && !hasCompletedIntake(profile)) return ProgressDay(date, emptyList())
        // A report keeps the plan/date/exercise key of its original assignment after a plan changes.
        val dayReports = records("report", patient, "*/$date/*").map { it.second.toReport() }.sortedByDescending(Report::createdAt)
        val schedule = TaskSchedule(storedPlans(patient), dayReports)
        return TreatmentAnalytics(schedule, today()).day(date)
    }

    private fun hasCompletedIntake(patient: Patient) = patient.age != null &&
        list("assessment", patient.id).any {
            !it.getBoolean("confirmed") && it.getString("templateId") == rivermeadDefinition.id
        }

    private fun schedule(patient: String) = TaskSchedule(storedPlans(patient), storedReports(patient))

    @Synchronized
    internal fun analytics(patient: String, date: LocalDate = today()): TreatmentAnalytics {
        requirePatient(patient)
        return TreatmentAnalytics(schedule(patient), date)
    }

    @Synchronized
    internal fun patientOverviews(date: LocalDate = today()): List<PatientOverview> {
        check(requireSession().role == Role.SPECIALIST) { "Сводка доступна специалисту." }
        return patients.map { patient ->
            val data = TreatmentAnalytics(schedule(patient.id), date)
            val week = data.week(date)
            PatientOverview(patient, data.summary(week), data.weeklyComparison(),
                data.reportHistory.count { it.reviewedAt == null },
                week.associate { it.date to completionOf(it.occurrences) })
        }
    }

    @Synchronized
    fun history(patient: String): List<Report> {
        requirePatient(patient)
        return storedReports(patient)
    }

    @Synchronized
    fun adherence(patient: String, through: LocalDate = today()): Adherence {
        requirePatient(patient)
        val schedule = schedule(patient)
        var date = schedule.firstDay ?: return Adherence(0, 0, null)
        var assigned = 0
        var completed = 0
        while (date <= through) {
            val tasks = schedule.tasks(date)
            assigned += tasks.size
            completed += tasks.count(Task::done)
            date = date.plusDays(1)
        }
        return Adherence(assigned, completed, if (assigned == 0) null else completed * 100 / assigned)
    }

    @Synchronized
    open fun report(task: Task, difficulty: String, note: String, media: String?) = treatmentChange {
        val patient = requirePatient(task.patientId, Role.PATIENT, Role.REPRESENTATIVE)
        check(hasCompletedIntake(patient)) { "Сначала заполните анкету и предварительный опрос." }
        require(task.date <= today()) { "Будущее задание пока нельзя выполнить." }
        val old = get("report", task.key)?.toReport()
        if (old != null && old.patientId == task.patientId) return@treatmentChange
        val actual = tasks(task.patientId, task.date).find { it.key == task.key }
            ?: error("Задание изменилось. Откройте актуальную программу.")
        require(difficulty.isNotBlank() && difficulty.length <= 100) { "Укажите сложность выполнения." }
        checkText(note)
        media?.let { name ->
            val file = checkedFile(name)
            validateAttachment(file)
            check(list("report").none { it.optNullableString("media") == name }) { "Файл уже прикреплён к другому отчёту." }
        }
        val report = Report(actual.key, patient.id, actual.date, actual.exercise.title, difficulty, note.trim(), media, now())
        put("report", report.key, patient.id, report.toJson())
    }

    @Synchronized
    open fun review(patient: String, key: String, rating: String, note: String) = treatmentChange {
        requirePatient(patient, Role.SPECIALIST)
        val report = reportFor(patient, key)
        require(rating.length <= 100 && (rating.isNotBlank() || note.isNotBlank())) { "Добавьте оценку или комментарий." }
        checkText(note)
        put("report", key, patient, report.copy(rating = rating.trim(), reviewNote = note.trim(), reviewedAt = now()).toJson())
    }

    @Synchronized
    open fun reviewQuality(patient: String, key: String, quality: ExerciseQuality?, note: String) = treatmentChange {
        requirePatient(patient, Role.SPECIALIST)
        val report = reportFor(patient, key)
        checkText(note)
        val reviewer = requireSession().id
        val time = now()
        val reviewed = report.copy(reviewNote = note.trim(), reviewedAt = time)
        val result = when {
            quality == report.quality -> reviewed
            quality == null -> reviewed.copy(quality = null, qualityAt = null, qualityReviewer = null, qualityReviewerName = null)
            else -> reviewed.copy(
                quality = quality, qualityAt = time, qualityReviewer = reviewer,
                qualityReviewerName = get("account", digest(reviewer))?.optNullableString("name"),
            )
        }
        put("report", key, patient, result.toJson())
    }

    private fun reportFor(patient: String, key: String): Report =
        get("report", key)?.toReport()?.takeIf { it.patientId == patient } ?: error("Отчёт недоступен.")

    @Synchronized
    fun chatContacts(patientId: String): List<ChatContact> {
        val patient = requirePatient(patientId)
        val user = requireSession()
        if (user.role != Role.SPECIALIST) {
            val name = activeSpecialistName(patient) ?: return emptyList()
            return listOf(ChatContact(ownConversation(patientId), name))
        }
        return listOf(ChatContact(Conversation(patientId), patient.name)) +
            records("account").filter { (_, record) -> record.isRepresentativeOf(patientId) }
                .map { (key, record) -> ChatContact(Conversation(patientId, key), record.getString("name")) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    @Synchronized
    internal fun chatParticipantName(patientId: String): String? = chatParticipantName(ownConversation(patientId))

    @Synchronized
    fun chatParticipantName(conversation: Conversation): String? {
        val patient = requireConversation(conversation)
        if (requireSession().role != Role.SPECIALIST) return activeSpecialistName(patient)
        return conversation.representative?.let { get("account", it)?.getString("name") } ?: patient.name
    }

    private fun activeSpecialistName(patient: Patient): String? = patient.specialistUsername?.let { login ->
        val record = get("account", digest(login))
        if (record?.specialistStatus() == SpecialistStatus.ACTIVE) record.getString("name") else null
    }

    @Synchronized
    internal fun ownConversation(patientId: String): Conversation = requireSession().let {
        Conversation(patientId, if (it.role == Role.REPRESENTATIVE) digest(it.id) else null)
    }

    private fun requireConversation(conversation: Conversation): Patient {
        val patient = requirePatient(conversation.patientId)
        val user = requireSession()
        val representative = conversation.representative
        if (representative == null) {
            check(user.role != Role.REPRESENTATIVE) { "Доступна только ваша переписка со специалистом." }
        } else {
            check(user.role == Role.SPECIALIST || (user.role == Role.REPRESENTATIVE && digest(user.id) == representative)) {
                "Доступна только ваша переписка со специалистом."
            }
            check(get("account", representative)?.isRepresentativeOf(patient.id) == true) { "Представитель недоступен." }
        }
        return patient
    }

    @Synchronized
    fun messages(patient: String): List<ChatMessage> = messages(ownConversation(patient))

    @Synchronized
    fun messages(conversation: Conversation): List<ChatMessage> {
        requireConversation(conversation)
        return list("message", conversation.patientId).map(JSONObject::toMessage)
            .filter { it.representative == conversation.representative }.asReversed()
    }

    fun send(patient: String, body: String) = send(ownConversation(patient), body)

    @Synchronized
    open fun send(conversation: Conversation, body: String, replyTo: String? = null) = transaction {
        val profile = requireConversation(conversation)
        check(activeSpecialistName(profile) != null) { "Для переписки нужно связать пациента с активным специалистом." }
        require(body.trim().length in 1..4000) { "Введите сообщение до 4000 символов." }
        if (replyTo != null) messageIn(conversation, replyTo)
        writeMessage(conversation, body.trim(), replyTo)
    }

    @Synchronized
    open fun forward(source: Conversation, messageId: String, target: Conversation) = transaction {
        check(source.patientId == target.patientId) { "Пересылка между разными пациентами недоступна." }
        requireConversation(source)
        val patient = requireConversation(target)
        check(activeSpecialistName(patient) != null) { "Чат недоступен." }
        writeMessage(target, messageIn(source, messageId).body, forwarded = true)
    }

    private fun messageIn(conversation: Conversation, id: String): ChatMessage =
        get("message", id)?.toMessage()?.takeIf {
            it.patientId == conversation.patientId && it.representative == conversation.representative
        } ?: error("Исходное сообщение недоступно.")

    private fun writeMessage(conversation: Conversation, body: String, replyTo: String? = null, forwarded: Boolean = false) {
        val message = ChatMessage(
            UUID.randomUUID().toString(), conversation.patientId, requireSession().role, body, now(),
            representative = conversation.representative, replyTo = replyTo, forwarded = forwarded
        )
        put("message", message.id, conversation.patientId, message.toJson())
    }

    fun readMessages(patient: String) = readMessages(ownConversation(patient))

    @Synchronized
    open fun readMessages(conversation: Conversation) = transaction {
        val signedIn = requireSession()
        messages(conversation).filter { it.readAt == null && (it.role == Role.SPECIALIST) != (signedIn.role == Role.SPECIALIST) }
            .forEach { put("message", it.id, conversation.patientId, it.copy(readAt = now()).toJson()) }
    }

    @Synchronized
    fun assessments(patient: String): List<Assessment> {
        requirePatient(patient)
        return list("assessment", patient).map(JSONObject::toAssessment)
    }

    @Synchronized
    open fun saveAssessment(
        patient: String, scores: Map<Int, Int>, aids: Map<Int, String>, reason: String,
        confirmed: Boolean, sourceId: String? = null, unavailable: Set<Int> = emptySet(),
        templateId: String = rivermeadDefinition.id, templateVersion: Int = rivermeadDefinition.version,
        conclusion: String = "",
    ): Assessment = transaction {
        val profile = requirePatient(patient)
        val assessor = requireSession()
        check((assessor.role == Role.SPECIALIST) == confirmed) { "Итоговую оценку подтверждает специалист." }
        val trimmedConclusion = conclusion.trim()
        check(assessor.role == Role.SPECIALIST || trimmedConclusion.isEmpty()) { "Только специалист может добавить заключение." }
        require(trimmedConclusion.length <= 2000) { "В заключении должно быть не больше 2000 символов." }
        val scale = scaleDefinitions[templateId to templateVersion] ?: error("Шкала или версия недоступна.")
        val fullScore = scale.total(scores, unavailable)
        require(aids.keys.all { it in scale.items } && aids.values.all { it.length <= 1000 }) { "Проверьте сведения о приспособлениях." }
        checkText(reason)
        if (confirmed) {
            require(fullScore != null || reason.isNotBlank()) { "Укажите причину отсутствия полной оценки." }
        } else {
            check(profile.age != null) { "Сначала заполните анкету пациента." }
            require(sourceId == null && scores.keys + unavailable == scale.items) { "Ответьте на все вопросы или отметьте, что не можете ответить." }
        }
        if (sourceId != null) {
            val records = assessments(patient)
            check(records.any { it.id == sourceId && !it.confirmed && it.templateId == scale.id &&
                it.templateVersion == scale.version }) { "Предварительный опрос недоступен." }
            check(records.none { it.sourceId == sourceId }) { "Оценка по этому опросу уже сохранена." }
        }
        val timestamp = now()
        val result = Assessment(UUID.randomUUID().toString(), patient, scores, aids, reason.trim(), confirmed,
            timestamp, fullScore.takeIf { confirmed }, timestamp.takeIf { confirmed }, sourceId, assessor.role,
            scale.id, scale.version, unavailable, trimmedConclusion)
        put("assessment", result.id, patient, result.toJson())
        result
    }

    @Synchronized
    open fun saveRetest(patient: String, days: Int) = transaction {
        val profile = requirePatient(patient, Role.SPECIALIST)
        require(days in 0..3650) { "Укажите интервал от 0 до 3650 дней." }
        writePatient(profile.copy(retestDays = days))
    }

    @Synchronized
    fun nextRetest(patient: String): LocalDate? {
        val profile = requirePatient(patient)
        if (profile.retestDays == 0) return null
        val last = assessments(patient).firstOrNull {
            it.confirmed && it.total != null && it.templateId == rivermeadDefinition.id
        } ?: return null
        return java.time.Instant.ofEpochMilli(last.createdAt).atZone(clock.zone).toLocalDate().plusDays(profile.retestDays.toLong())
    }

    @Synchronized
    open fun mediaFile(name: String): File {
        val signedIn = requireSession()
        val scope = if (signedIn.role == Role.ADMIN) emptyList() else patients
        val allowed = exercises().any { it.video == name } || scope.any { patient ->
            storedReports(patient.id).any { it.media == name } ||
                storedPlans(patient.id).any { plan -> plan.entries.any { it.exercise?.video == name } }
        }
        check(allowed) { "Медиафайл недоступен для этой учётной записи." }
        return checkedFile(name, libraryMediaDir).takeIf(File::isFile) ?: checkedFile(name).also {
            check(it.isFile) { "Медиафайл отсутствует на устройстве." }
        }
    }

    private fun validateAttachment(file: File) {
        require(file.isFile) { "Вложение недоступно. Выберите файл ещё раз." }
        val size = file.length()
        require(size > 0) { "Выбранный файл пуст." }
        val limit = if (file.extension in videoExtensions) videoLimit else maxImageSize
        require(size <= limit) { "Размер файла превышает ${sizeLabel(limit)}." }
    }

    protected fun checkedFile(name: String, directory: File = mediaDir): File {
        require(name.matches(Regex("[0-9a-fA-F-]{36}\\.(mp4|webm|3gp|mov|mkv|jpg|jpeg|png|webp|gif|heic|heif|avif)"))) {
            "Недопустимое имя локального медиафайла."
        }
        UUID.fromString(name.substringBefore('.'))
        return File(directory, name)
    }

    private fun checkText(vararg values: String) {
        require(values.all { it.length <= 6000 }) { "Текст должен содержать не более 6000 символов." }
    }

    protected fun account(id: String) = get("account", digest(id))?.let {
        Account(id, Role.valueOf(it.getString("role")), it.optNullableString("patient"),
            Base64.getDecoder().decode(it.optString("salt", "")), Base64.getDecoder().decode(it.optString("hash", "")),
            it.specialistStatus())
    }

    protected fun writeAccount(
        id: String, name: String, role: Role, patient: String?, password: String,
        status: SpecialistStatus = SpecialistStatus.PENDING,
    ) {
        val salt = ByteArray(16).also(random::nextBytes)
        val hash = passwordHash(password, salt)
        put("account", digest(id), "", obj("name" to name, "login" to id, "role" to role.name, "patient" to patient,
            "status" to status.name,
            "salt" to Base64.getEncoder().encodeToString(salt), "hash" to Base64.getEncoder().encodeToString(hash)))
    }

    protected fun writePatient(p: Patient) = put("patient", p.id, p.id, p.toJson())

}

internal fun passwordHash(password: String, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(password.toCharArray(), salt, 310_000, 256)
    return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
    finally { spec.clearPassword() }
}

internal fun digest(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)),
)

internal fun obj(vararg fields: Pair<String, Any?>) = JSONObject().apply {
    for ((key, value) in fields) put(key, value ?: JSONObject.NULL)
}

internal fun JSONObject.optNullableString(key: String) = if (isNull(key)) null else getString(key)
internal fun JSONObject.optNullableInt(key: String) = if (isNull(key)) null else getInt(key)
internal fun JSONObject.optNullableLong(key: String) = if (isNull(key)) null else getLong(key)
internal fun JSONObject.specialistStatus() = SpecialistStatus.valueOf(optString("status", SpecialistStatus.PENDING.name))
internal fun JSONObject.isRepresentativeOf(patientId: String): Boolean =
    optString("role") == Role.REPRESENTATIVE.name && optNullableString("patient") == patientId
internal fun JSONObject.items(key: String): List<JSONObject> = getJSONArray(key).let { array ->
    List(array.length()) { array.getJSONObject(it) }
}
internal fun JSONObject.intSet(key: String) = optJSONArray(key)?.let { array ->
    List(array.length()) { array.getInt(it) }.toSet()
}.orEmpty()
internal fun <T> JSONObject.intMap(key: String, read: JSONObject.(String) -> T): Map<Int, T> =
    getJSONObject(key).let { data -> data.keys().asSequence().associate { it.toInt() to data.read(it) } }
internal fun Map<Int, *>.toJson() = JSONObject().apply { for ((key, value) in this@toJson) put(key.toString(), value) }

internal fun Patient.toJson() = obj("id" to id, "name" to name, "age" to age, "diagnosis" to diagnosis,
    "eventDate" to eventDate, "contraindications" to contraindications, "info" to info, "retestDays" to retestDays,
    "specialistNote" to specialistNote, "specialistUsername" to specialistUsername)
internal fun JSONObject.toPatient() = Patient(getString("id"), getString("name"), optNullableInt("age"),
    getString("diagnosis"), getString("eventDate"), getString("contraindications"), getString("info"),
    getInt("retestDays"), getString("specialistNote"), optNullableString("specialistUsername"))

internal fun Exercise.toJson() = obj("id" to id, "title" to title, "category" to category, "description" to description,
    "steps" to steps, "equipment" to equipment, "difficulty" to difficulty, "minutes" to minutes,
    "repetitions" to repetitions, "notes" to notes, "video" to video, "demo" to demo,
    "publication" to publication.name, "version" to version)
internal fun JSONObject.toExercise() = Exercise(getString("id"), getString("title"), getString("category"),
    getString("description"), getString("steps"), getString("equipment"), getString("difficulty"), getInt("minutes"),
    getInt("repetitions"), getString("notes"), optNullableString("video"), getBoolean("demo"),
    Publication.valueOf(optString("publication", Publication.PUBLISHED.name)), optInt("version", 1))

internal fun SpecialistApplication.toJson() = obj(
    "id" to id, "name" to name, "login" to login, "contact" to contact, "specialty" to specialty,
    "education" to education, "notes" to notes, "document" to document, "status" to status.name,
    "feedback" to feedback, "activated" to activated, "codeExpires" to codeExpires,
)
internal fun JSONObject.toSpecialistApplication() = SpecialistApplication(
    getString("id"), getString("name"), getString("login"), getString("contact"), getString("specialty"),
    getString("education"), getString("notes"), getString("document"), ApplicationStatus.valueOf(getString("status")),
    getString("feedback"), getBoolean("activated"), optNullableLong("codeExpires"),
)

internal fun PlanEntry.toJson() = obj("exerciseId" to exerciseId, "days" to JSONArray(days), "repetitions" to repetitions,
    "minutes" to minutes, "instructions" to instructions, "exercise" to exercise?.toJson())
internal fun JSONObject.toPlanEntry() = PlanEntry(getString("exerciseId"), intSet("days"), getInt("repetitions"),
    getInt("minutes"), getString("instructions"), optJSONObject("exercise")?.toExercise())
internal fun Plan.toJson() = obj("id" to id, "patientId" to patientId, "createdAt" to createdAt,
    "entries" to JSONArray(entries.map(PlanEntry::toJson)), "start" to start.toString(), "end" to end?.toString())
internal fun JSONObject.toPlan() = Plan(getString("id"), getString("patientId"), getLong("createdAt"),
    items("entries").map(JSONObject::toPlanEntry), LocalDate.parse(getString("start")), optNullableString("end")?.let(LocalDate::parse))

internal fun Report.toJson() = obj("key" to key, "patientId" to patientId, "date" to date.toString(),
    "exerciseTitle" to exerciseTitle, "difficulty" to difficulty, "note" to note, "media" to media, "createdAt" to createdAt,
    "rating" to rating, "reviewNote" to reviewNote, "reviewedAt" to reviewedAt, "quality" to quality?.name,
    "qualityAt" to qualityAt, "qualityReviewer" to qualityReviewer, "qualityReviewerName" to qualityReviewerName)
internal fun JSONObject.toReport() = Report(getString("key"), getString("patientId"), LocalDate.parse(getString("date")),
    getString("exerciseTitle"), getString("difficulty"), getString("note"), optNullableString("media"), getLong("createdAt"),
    getString("rating"), getString("reviewNote"), optNullableLong("reviewedAt"),
    optNullableString("quality")?.let(ExerciseQuality::valueOf), optNullableLong("qualityAt"),
    optNullableString("qualityReviewer"), optNullableString("qualityReviewerName"))

internal fun ChatMessage.toJson() = obj("id" to id, "patientId" to patientId, "role" to role.name, "body" to body,
    "createdAt" to createdAt, "readAt" to readAt, "representative" to representative, "replyTo" to replyTo, "forwarded" to forwarded)
internal fun JSONObject.toMessage() = ChatMessage(getString("id"), getString("patientId"), Role.valueOf(getString("role")),
    getString("body"), getLong("createdAt"), optNullableLong("readAt"),
    optNullableString("representative"), optNullableString("replyTo"), optBoolean("forwarded"))

internal fun Assessment.toJson() = obj("id" to id, "patientId" to patientId, "scores" to scores.toJson(), "aids" to aids.toJson(),
    "reason" to reason, "confirmed" to confirmed, "createdAt" to createdAt, "total" to total, "reviewedAt" to reviewedAt,
    "sourceId" to sourceId, "role" to role.name, "templateId" to templateId, "templateVersion" to templateVersion,
    "unavailable" to JSONArray(unavailable)).apply {
    if (conclusion.isNotEmpty()) put("conclusion", conclusion)
}
internal fun JSONObject.toAssessment() = Assessment(getString("id"), getString("patientId"), intMap("scores", JSONObject::getInt),
    intMap("aids", JSONObject::getString), getString("reason"), getBoolean("confirmed"), getLong("createdAt"), optNullableInt("total"),
    optNullableLong("reviewedAt"), optNullableString("sourceId"), Role.valueOf(getString("role")), getString("templateId"),
    getInt("templateVersion"), intSet("unavailable"), optNullableString("conclusion").orEmpty())
