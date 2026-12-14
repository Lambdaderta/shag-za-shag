package ru.shagzashagom

import android.media.ThumbnailUtils
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
internal fun <T> readJournal(store: Store, vararg keys: Any?, revision: Int = 0, read: () -> T): Result<T>? = key(store, keys.toList()) {
    produceState<Result<T>?>(null, revision, store.snapshotRevision()) {
        value = withContext(Dispatchers.IO) { runCatching(read) }
    }.value
}

@Composable
internal fun JournalReadStatus(title: String, failure: Throwable?) {
    Page(title) {
        if (failure == null) CircularProgressIndicator(Modifier.size(28.dp)) else ErrorLine(errorText(failure))
    }
}

private data class PatientDay(val tasks: List<Task>, val retest: LocalDate?, val hasSpecialist: Boolean)

@Suppress("DEPRECATION")
@Composable
private fun ExercisePoster(store: Store, attachment: String, title: String) {
    val bounds = Modifier.fillMaxWidth().aspectRatio(2.65f).clip(MaterialTheme.shapes.small)
    val isPhoto = attachment.substringAfterLast('.') in imageExtensions
    if (store.isOnline && !isPhoto) return
    val poster by produceState<ImageBitmap?>(null, store, attachment) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val file = store.mediaFile(attachment)
                if (isPhoto) decodeMediaPhoto(file, 720)
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ThumbnailUtils.createVideoThumbnail(file, Size(720, 320), null).asImageBitmap()
                } else ThumbnailUtils.createVideoThumbnail(file.path, MediaStore.Video.Thumbnails.MINI_KIND)?.asImageBitmap()
            }.getOrNull()
        }
    }
    poster?.let {
        Image(it, if (isPhoto) "Фото к упражнению «$title»" else "Кадр из видеоинструкции «$title»",
            contentScale = ContentScale.Fit, modifier = bounds)
    }
}

@Composable
internal fun JournalLink(title: String, detail: String? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.outlineVariant)
    Row(
        Modifier.fillMaxWidth().clickable(role = SemanticRole.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        Canvas(Modifier.size(16.dp)) {
            val x = size.width
            val y = size.height
            val middle = Offset(x * .68f, y * .5f)
            drawLine(colors.primary, Offset(x * .38f, y * .2f), middle, 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(colors.primary, middle, Offset(x * .38f, y * .8f), 1.8.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
internal fun PatientHome(store: Store, patient: Patient, profileRequired: Boolean, needsSurvey: Boolean, navigate: (String) -> Unit) {
    val today = currentProgressDate()
    if (profileRequired || needsSurvey) {
        Page("Начало занятий", patient.name) {
            Text(if (profileRequired) "Шаг 1 из 2" else "Шаг 2 из 2",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(if (profileRequired) "Анкета пациента" else "Первичный опрос Ривермид",
                style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            if (profileRequired) {
                Text("Укажите возраст и известные ограничения. Затем ответьте на вопросы о повседневных делах.")
                MainButton("Открыть анкету", { navigate("intake") })
            } else {
                Text("Анкета сохранена. Отметьте, что вы делаете самостоятельно и где нужна помощь.")
                MainButton("Заполнить опрос", { navigate("assessment") })
            }
            JournalLink("Библиотека упражнений") { navigate("library") }
        }
        return
    }
    val revision by store.treatmentChanges.collectAsStateWithLifecycle()
    val loaded by produceState<Result<PatientDay>?>(null, store, patient.id, today, revision) {
        value = withContext(Dispatchers.IO) {
            runCatching { PatientDay(store.tasks(patient.id, today), store.nextRetest(patient.id), store.patient(patient.id).specialistUsername != null) }
        }
    }
    Page("Задания на сегодня", "${patient.name} · ${today.format(DateFormats.full)}") {
        val snapshot = loaded?.getOrNull()
        if (snapshot == null) {
            loaded?.exceptionOrNull()?.let { ErrorLine(errorText(it)) } ?: CircularProgressIndicator(Modifier.size(26.dp))
            return@Page
        }
        val (tasks, retest, hasSpecialist) = snapshot
        val next = tasks.firstOrNull { !it.done }
        val done = tasks.count { it.done }
        if (tasks.isNotEmpty()) {
            Text("Выполнено $done из ${tasks.size}", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            LinearProgressIndicator(progress = { done.toFloat() / tasks.size }, modifier = Modifier.fillMaxWidth())
            if (next != null) {
                next.exercise.video?.let { key(it) { ExercisePoster(store, it, next.exercise.title) } }
                Text(next.exercise.title, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() })
                Text("${next.exercise.category} · ${next.repetitions} повт. · ${next.minutes} мин.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                MainButton("Начать упражнение", { navigate("begin") })
            } else Text("Все задания на сегодня выполнены.", style = MaterialTheme.typography.titleLarge)
            val others = tasks.filter { it.key != next?.key }
            if (others.isNotEmpty()) {
                var expanded by rememberSaveable(patient.id, today.toString()) { mutableStateOf(false) }
                Column {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Свернуть список" else if (next == null) "Выполненные задания (${others.size})"
                            else "Другие задания (${others.size})")
                    }
                    if (expanded) others.forEach { task ->
                        JournalLink(task.exercise.title, if (task.done) "Выполнено" else "${task.repetitions} повт. · ${task.minutes} мин.") {
                            navigate("task:${task.key}")
                        }
                    }
                }
            }
        } else if (!hasSpecialist) {
            Text("Специалист ещё не выбран", style = MaterialTheme.typography.titleLarge)
            if (store.role == Role.PATIENT) {
                Text("Укажите логин эрготерапевта, чтобы он увидел вашу анкету и назначил занятия.")
                MainButton("Выбрать специалиста", { navigate("link") })
            } else Text("Пациент может выбрать специалиста в настройках своего аккаунта.")
        } else Text("На сегодня упражнений нет.", style = MaterialTheme.typography.titleLarge)
        Column {
            JournalLink("Расписание занятий", if (tasks.isEmpty()) null else "Все упражнения и отчёты за день") { navigate("today") }
            if (retest != null && today >= retest) {
                JournalLink("Пройти повторный опрос", "Назначен на ${retest.format(DateFormats.short)}") { navigate("assessment") }
            } else {
                JournalLink("Опрос и история оценок", retest?.let { "Следующий опрос ${it.format(DateFormats.short)}" }) { navigate("assessment") }
            }
            JournalLink("Библиотека упражнений") { navigate("library") }
        }
    }
}

@Composable
internal fun SpecialistHome(store: Store, select: (String, String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var waitingOnly by rememberSaveable { mutableStateOf(false) }
    val date = currentProgressDate()
    val revision by store.treatmentChanges.collectAsStateWithLifecycle()
    val overview by produceState<Result<List<PatientOverview>>?>(null, store, date, revision) {
        value = withContext(Dispatchers.IO) { runCatching { store.patientOverviews(date) } }
    }
    val patients = overview?.getOrNull()
    if (patients.isNullOrEmpty()) {
        Page("Ваши пациенты", weekInterval(date).display()) {
            when {
                overview == null -> CircularProgressIndicator(Modifier.size(28.dp))
                overview?.exceptionOrNull() != null -> ErrorLine(errorText(requireNotNull(overview?.exceptionOrNull())))
                else -> {
                    Text("Пока нет пациентов", style = MaterialTheme.typography.titleLarge)
                    Text("Передайте пациенту ваш логин. Когда он выберет вас в настройках, здесь появятся его карточка и отчёты.")
                }
            }
        }
        return
    }
    val total = remember(patients) { patients.fold(Completion()) { sum, row -> sum + row.currentWeek.completion } }
    val unreviewed = remember(patients) { patients.sumOf(PatientOverview::newReports) }
    val results = remember(patients, search, waitingOnly) {
        patients.filter { it.patient.name.contains(search.trim(), ignoreCase = true) && (!waitingOnly || it.newReports > 0) }
            .sortedWith(compareByDescending<PatientOverview> { it.newReports > 0 }.thenBy { it.patient.name.lowercase() })
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("Ваши пациенты", style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.semantics { heading() })
                    Text(weekInterval(date).display(), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PortfolioWeek(patients, date)
                    Text("За неделю выполнено ${total.done} из ${total.assigned}. Пропущено ${total.missed}.")
                    if (total.planned > 0) {
                        Text("Запланировано до конца недели: ${total.planned}.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Field("Поиск по ФИО", search, { search = it.take(120) })
                    FilterChip(selected = waitingOnly, onClick = { waitingOnly = !waitingOnly },
                        label = { Text("Отчёты на проверку ($unreviewed)") }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            if (results.isEmpty()) item {
                Text(if (waitingOnly && search.isBlank()) "Все отчёты проверены." else "Пациенты не найдены.")
            }
            items(results, key = { it.patient.id }) { row ->
                Column {
                    val completion = row.currentWeek.completion
                    JournalLink(row.patient.name, if (completion.assigned == 0) "Назначений на неделю нет"
                        else "Выполнено ${completion.done} из ${completion.assigned} · Пропущено ${completion.missed}") {
                        select(row.patient.id, "card")
                    }
                    row.weeklyChange.completionDelta?.let { delta ->
                        Text("За две завершённые недели: ${delta.deltaLabel()}",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (row.newReports > 0) {
                        TextButton(onClick = { select(row.patient.id, "reports") }) { Text("Проверить отчёты (${row.newReports})") }
                    }
                    TextButton(onClick = { select(row.patient.id, "progress") }) { Text("Открыть аналитику") }
                }
            }
        }
    }
}

private data class PatientCardData(
    val patient: Patient, val latestPlan: Plan?, val reports: Int, val waiting: Int,
    val pendingAssessments: Int, val representatives: List<ChatContact>,
)

@Composable
internal fun PatientCard(
    store: Store, patientId: String, navigate: (String) -> Unit, openRepresentative: (String) -> Unit,
) {
    val action = rememberStoreAction("Сохраняем заметку…")
    val loaded = readJournal(store, patientId) {
        val reports = store.history(patientId)
        val assessments = store.assessments(patientId)
        val confirmed = assessments.filter { it.confirmed }.mapNotNull { it.sourceId }.toSet()
        PatientCardData(
            store.patient(patientId), store.plans(patientId).maxByOrNull { it.createdAt }, reports.size,
            reports.count { it.reviewedAt == null }, assessments.count { !it.confirmed && it.id !in confirmed },
            store.chatContacts(patientId).filter { it.conversation.representative != null },
        )
    }
    val details = loaded?.getOrNull()
    if (details == null) {
        JournalReadStatus("Карточка пациента", loaded?.exceptionOrNull())
        return
    }
    val (patient, latestPlan, total, waiting, pendingAssessments, representatives) = details
    var savedNote by remember(patientId, patient.specialistNote) { mutableStateOf(patient.specialistNote) }
    var draftNote by rememberSaveable(patientId) { mutableStateOf<String?>(null) }
    val note = draftNote ?: savedNote
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Page(patient.name, "Карточка пациента") {
        Panel {
            Text("Анкета", style = MaterialTheme.typography.titleLarge)
            Text(patient.age?.let { "Возраст: $it" } ?: "Возраст пока не указан")
            Text("Диагноз со слов пациента: ${patient.diagnosis.ifBlank { "не указан" }}")
            if (patient.eventDate.isNotBlank()) {
                val date = parseEventDate(eventDateDigits(patient.eventDate).orEmpty())
                Text("Дата события: ${date?.format(DateFormats.short) ?: patient.eventDate}")
            }
            Text("Противопоказания: ${patient.contraindications.ifBlank { "не указаны" }}")
            if (patient.info.isNotBlank()) Text(patient.info)
        }
        Text(latestPlan?.let { "Упражнений в последней программе: ${it.entries.size}." }
            ?: "Программа пока не назначена.", style = MaterialTheme.typography.titleMedium)
        MainButton("Открыть программу", { navigate("therapy") })
        Column {
            JournalLink("Отчёты о занятиях", "Всего: $total. На проверку: $waiting.") { navigate("reports") }
            JournalLink("Результаты тестирования",
                if (pendingAssessments > 0) "Опросы на рассмотрении: $pendingAssessments" else null) { navigate("assessment") }
            JournalLink("Динамика и история занятий") { navigate("progress") }
            JournalLink("Чат с пациентом") { navigate("chat") }
            for (representative in representatives) {
                JournalLink("Чат с представителем", representative.name) {
                    openRepresentative(requireNotNull(representative.conversation.representative))
                }
            }
        }
        Panel {
            Text("Заметка специалиста", style = MaterialTheme.typography.titleMedium)
            Field("Заметка", note, { draftNote = it.take(2000); status = null }, lines = 3)
            ErrorLine(error)
            status?.let { Text(it) }
            SecondaryButton("Сохранить заметку") {
                action.run({ store.setSpecialistNote(patientId, note) }, {
                    savedNote = note.trim()
                    draftNote = null
                    error = null
                    status = "Заметка сохранена."
                }, { error = errorText(it) })
            }
        }
    }
}

@Composable
internal fun SettingsScreen(store: Store, patientId: String?, role: Role, onLogout: () -> Unit, onProfile: () -> Unit) {
    var logoutError by rememberSaveable { mutableStateOf<String?>(null) }
    Page("Настройки") {
        AppearancePanel()
        if (patientId != null) {
            if (role == Role.PATIENT) {
                SecondaryButton("Редактировать анкету", onProfile)
                SpecialistLinkSettings(store, patientId)
                RepresentativeSettings(store, patientId)
            }
            if (!store.isDemo) ReminderSettings(patientId)
        }
        Panel {
            Text("Сессия", style = MaterialTheme.typography.titleMedium)
            Text(when (role) {
                Role.PATIENT -> "Вы вошли как пациент."
                Role.REPRESENTATIVE -> "Вы вошли как представитель пациента."
                Role.SPECIALIST -> "Вы вошли как специалист."
                Role.ADMIN -> "Вы вошли как администратор."
            })
            ErrorLine(logoutError)
            SecondaryButton("Выйти из аккаунта") {
                runCatching(onLogout).onFailure { logoutError = errorText(it) }
            }
        }
    }
}

@Composable
private fun RepresentativeSettings(store: Store, patientId: String) {
    val action = rememberStoreAction("Создаём приглашение…")
    var invite by remember { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Panel {
        Text("Представитель", style = MaterialTheme.typography.titleMedium)
        Text("Пригласите родственника или социального работника. Он введёт одноразовый код при регистрации своего аккаунта.")
        Text("Представитель сможет просматривать сведения пациента, помогать с анкетой и заданиями и вести свой чат со специалистом. Специалист сможет пересылать ему сообщения по этому пациенту.")
        invite?.let {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(it, style = MaterialTheme.typography.titleLarge)
            }
            Text("Передайте код только вашему представителю. Код действует 30 минут.")
        }
        ErrorLine(error)
        SecondaryButton("Создать код приглашения") {
            action.run({ store.createRepresentativeInvite(patientId) }, {
                error = null
                invite = it
            }, { error = errorText(it) })
        }
    }
}

@Composable
internal fun SpecialistLinkPage(store: Store, patientId: String, saved: () -> Unit) {
    Page("Выбор специалиста") { SpecialistLinkSettings(store, patientId, saved) }
}

@Composable
private fun SpecialistLinkSettings(store: Store, patientId: String, saved: (() -> Unit)? = null) {
    val action = rememberStoreAction("Обновляем доступ…")
    var login by rememberSaveable { mutableStateOf("") }
    var linked by remember(patientId, store.snapshotRevision()) {
        mutableStateOf(runCatching { store.patient(patientId).specialistUsername }.getOrNull())
    }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    val target = confirm
    if (target != null) {
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (target.isBlank()) "Отвязать специалиста?" else "Открыть данные специалисту?") },
            text = { Text(if (target.isBlank()) "Текущий специалист потеряет доступ к вашей карточке."
                else "Пользователь «$target» получит доступ к вашей анкете, оценкам, заданиям, отчётам и чату.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    action.run({ store.attachSpecialist(patientId, target) }, {
                        error = null
                        linked = target.takeIf { it.isNotBlank() }
                        status = if (linked == null) "Специалист отвязан." else "Специалист привязан."
                        saved?.invoke()
                    }, { error = errorText(it); status = null })
                }) { Text("Подтвердить") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Отмена") } }
        )
    }
    Panel {
        Text("Ваш специалист", style = MaterialTheme.typography.titleMedium)
        Text(linked?.let { "Текущий логин: $it" } ?: "Специалист пока не выбран.")
        Text("Укажите логин специалиста, которому хотите открыть анкету, оценки, отчёты и переписку.")
        Field("Логин специалиста", login, { login = it.take(64) }, keyboard = KeyboardType.Ascii)
        ErrorLine(error)
        status?.let { Text(it) }
        SecondaryButton("Привязать специалиста") {
            if (login.isBlank()) error = "Укажите логин специалиста."
            else confirm = login.trim()
        }
        if (linked != null) SecondaryButton("Отвязать специалиста") { confirm = "" }
    }
}
