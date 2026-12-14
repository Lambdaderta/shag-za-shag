package ru.shagzashagom

import android.app.DatePickerDialog
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val dateFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("ru"))
private val weekdays = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
private val difficulties = listOf("Легко", "Нормально", "Тяжело")
private fun LocalDate.display(): String = format(dateFormat)

private val entriesSaver = listSaver<SnapshotStateList<PlanEntry>, Bundle>(
    save = { entries -> entries.map { entry ->
        Bundle().apply {
            putString("exercise", entry.exerciseId)
            putIntArray("days", entry.days.toIntArray())
            putInt("repetitions", entry.repetitions)
            putInt("minutes", entry.minutes)
            putString("instructions", entry.instructions)
            (entry.exercise?.version ?: entry.selectedVersion)?.let { putInt("version", it) }
        }
    } },
    restore = { entries -> mutableStateListOf<PlanEntry>().apply {
        entries.forEach { saved ->
            add(PlanEntry(requireNotNull(saved.getString("exercise")), (saved.getIntArray("days") ?: intArrayOf()).toSet(),
                saved.getInt("repetitions"), saved.getInt("minutes"), saved.getString("instructions").orEmpty(),
                selectedVersion = saved.getInt("version").takeIf { it > 0 }))
        }
    } }
)

@Composable
private fun TherapyHeading(label: String) {
    Text(label, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun LargeChoice(selected: Boolean, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilterChip(selected, onClick, label = { Text(label) }, modifier = modifier.heightIn(min = 52.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(options: List<String>, selected: String?, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option -> LargeChoice(selected == option, option, { onSelect(option) }) }
    }
}

@Composable
fun TodayScreen(store: Store, patientId: String, onProgress: () -> Unit, beginFirst: Boolean = false, initialTaskKey: String? = null) {
    var chosenDate by rememberSaveable(patientId) { mutableStateOf<String?>(null) }
    var openFirst by rememberSaveable(patientId, beginFirst) { mutableStateOf(beginFirst) }
    var selectedTaskKey by rememberSaveable(patientId, beginFirst, initialTaskKey) { mutableStateOf(initialTaskKey) }
    var filmingHelp by rememberSaveable(patientId) { mutableStateOf(false) }
    var showingPlan by rememberSaveable(patientId) { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var notice by rememberSaveable(patientId) { mutableStateOf<String?>(null) }
    val today = currentProgressDate()
    val date = chosenDate?.let(LocalDate::parse) ?: today
    val loaded = readJournal(store, patientId, date, revision = revision) { store.scheduledDay(patientId, date) }
    val day = loaded?.getOrNull()
    if (day == null) {
        JournalReadStatus("Расписание занятий", loaded?.exceptionOrNull())
        return
    }
    val selected = if (openFirst) day.occurrences.firstOrNull { !it.task.done }
        else day.occurrences.find { it.task.key == selectedTaskKey }
    LaunchedEffect(openFirst, selected?.task?.key) {
        if (openFirst && selected != null) {
            selectedTaskKey = selected.task.key
            openFirst = false
        }
    }
    fun closeTask() {
        openFirst = false
        selectedTaskKey = null
    }
    BackHandler(enabled = selected != null || showingPlan) {
        if (showingPlan) showingPlan = false else closeTask()
    }

    if (filmingHelp) {
        AlertDialog(
            onDismissRequest = { filmingHelp = false },
            title = { Text("Как снять видеоотчёт") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Уточните, согласен ли пациент на запись.")
                    Text("Поставьте телефон устойчиво. Выберите ракурс, в котором видно действие, которое попросил показать специалист.")
                    Text("Начните запись до задания. По возможности исключите из кадра документы и других людей.")
                    Text(if (store.isOnline) "Перед отправкой проверьте запись. Ваш специалист увидит её в отчёте."
                        else "Перед сохранением проверьте запись. Она появится в карточке пациента.")
                }
            },
            confirmButton = { MainButton("Понятно", { filmingHelp = false }) }
        )
    }

    if (showingPlan) {
        val fetchedPlans = readJournal(store, patientId) { store.plans(patientId) }
        val plans = fetchedPlans?.getOrNull()
        if (plans == null) {
            JournalReadStatus("Назначенная программа", fetchedPlans?.exceptionOrNull())
            return
        }
        val current = planForDate(plans, today)
        val upcoming = plans.map { it.start }.distinct().sorted().filter { it > today }.firstNotNullOfOrNull { start ->
            planForDate(plans, start)?.takeIf { it.start == start }
        }
        Page("Назначенная программа") {
            current?.let { PlanCard(it) }
            if (upcoming != null) {
                if (current != null) TherapyHeading("Следующая программа")
                PlanCard(upcoming)
            }
            if (current == null && upcoming == null) Panel { Text("Действующей программы пока нет.") }
            SecondaryButton("К заданиям") { showingPlan = false }
        }
        return
    }

    if (selected != null) {
        key(selected.task.key) {
            TaskScreen(store, selected.task, selected.report, ::closeTask, { filmingHelp = true }) {
                closeTask()
                revision++
                notice = "Отчёт сохранён."
            }
        }
        return
    }

    val tasks = day.occurrences.map(Occurrence::task)
    val completed = tasks.count { it.done }
    Page(if (date == today) "Задания на сегодня" else "Задания на дату", date.display()) {
        notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium) }
        if (tasks.isEmpty()) {
            Text("На этот день упражнений нет.", style = MaterialTheme.typography.titleLarge)
        } else {
            Text("Выполнено $completed из ${tasks.size}", style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(progress = { completed.toFloat() / tasks.size }, modifier = Modifier.fillMaxWidth())
            Column {
                tasks.forEach { task ->
                    val state = when {
                        task.done -> "Выполнено"
                        date > today -> "Запланировано"
                        date < today -> "Пропущено"
                        else -> "К выполнению"
                    }
                    JournalLink(task.exercise.title, "$state · ${task.repetitions} повт. · ${task.minutes} мин.") {
                        openFirst = false
                        selectedTaskKey = task.key
                        notice = null
                    }
                }
            }
        }
        DateControl("Изменить дату", date) { closeTask(); chosenDate = it.takeUnless { day -> day == today }?.toString(); notice = null }
        if (date != today) SecondaryButton("К сегодняшним заданиям") { closeTask(); chosenDate = null; notice = null }
        Column {
            JournalLink("Назначенная программа") { showingPlan = true }
            JournalLink("Мой прогресс", onClick = onProgress)
            JournalLink("Как снять видеоотчёт") { filmingHelp = true }
        }
    }
}

@Composable
private fun TaskScreen(store: Store, task: Task, oldReport: Report?, goBack: () -> Unit, help: () -> Unit, saved: () -> Unit) {
    val context = LocalContext.current
    val action = rememberStoreAction("Сохраняем отчёт…")
    var reporting by rememberSaveable { mutableStateOf(false) }
    var difficulty by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var attachment by rememberSaveable { mutableStateOf<String?>(null) }
    var mediaBusy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    fun leave() {
        attachment?.let { discardDraftMedia(context, it) }
        attachment = null
        goBack()
    }
    BackHandler {
        if (!mediaBusy && !action.busy) {
            if (reporting) reporting = false else leave()
        }
    }
    if (reporting) {
        Page("Отчёт о занятии", task.exercise.title) {
            TherapyHeading("Как прошло упражнение?")
            Choices(difficulties, difficulty) { difficulty = it }
            Field("Комментарий (необязательно)", note, { note = it.take(2000) }, lines = 2)
            MediaField(store, attachment, { attachment = it }, onBusy = { mediaBusy = it }, allowRecord = true)
            ErrorLine(error)
            MainButton("Сохранить отчёт", {
                val selectedMedia = attachment
                val rating = difficulty
                val comment = note
                action.run({ store.report(task, rating, comment, selectedMedia) },
                    { attachment = null; saved() }, { error = errorText(it) })
            }, enabled = !mediaBusy && !action.busy && difficulty.isNotBlank())
            if (!mediaBusy && !action.busy) Column {
                JournalLink("Как снять видеоотчёт", onClick = help)
                JournalLink("Вернуться к упражнению") { reporting = false }
            }
        }
        return
    }

    Page(task.exercise.title, task.date.display()) {
        Text("${task.repetitions} повт. · ${task.minutes} мин.", style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary)
        if (task.exercise.demo) Text("Демонстрационное упражнение.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        ExerciseContents(store, task.exercise, showNotes = true)
        if (task.instructions.isNotBlank()) {
            TherapyHeading("Комментарий специалиста")
            Text(task.instructions)
        }
        if (task.done) {
            oldReport?.let { ReportCard(store, it) }
        } else if (task.date.isAfter(LocalDate.now())) {
            Text("Отчёт можно сохранить в день занятия.")
        } else {
            MainButton("Завершить упражнение", { reporting = true })
        }
        JournalLink("К расписанию", onClick = ::leave)
    }
}

@Composable
fun TherapyScreen(store: Store, patientId: String, title: String = "Программа и отчёты", initialTab: String = "program") {
    var tab by rememberSaveable(patientId, initialTab) { mutableStateOf(initialTab) }
    var revision by remember { mutableIntStateOf(0) }
    val loaded = readJournal(store, patientId, revision = revision) {
        Triple(store.patient(patientId).name, store.plans(patientId), store.history(patientId))
    }
    val data = loaded?.getOrNull()
    if (data == null) {
        JournalReadStatus(title, loaded?.exceptionOrNull())
        return
    }
    val (name, plans, reports) = data
    val latest = plans.maxByOrNull { it.createdAt }
    BackHandler(enabled = tab != "program") { tab = "program" }
    when (tab) {
        "edit" -> PlanEditor(store, patientId, latest, { tab = "program" }) {
            revision++
            tab = "program"
        }
        "history" -> Page("История программ", name) {
            plans.sortedByDescending { it.createdAt }.forEach { plan -> key(plan.id) { PlanCard(plan) } }
            if (plans.isEmpty()) Text("Назначений пока нет.")
            SecondaryButton("К текущей программе") { tab = "program" }
        }
        "reports" -> {
            val pending = reports.count { it.reviewedAt == null }
            var onlyPending by rememberSaveable { mutableStateOf(initialTab == "reports" && pending > 0) }
            val visible = remember(reports, onlyPending) { if (onlyPending) reports.filter { it.reviewedAt == null } else reports }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth(),
                    contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Отчёты о занятиях", style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.semantics { heading() })
                            Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FilterChip(onlyPending, { onlyPending = !onlyPending }, label = { Text("На проверку ($pending)") })
                        }
                    }
                    if (visible.isEmpty()) item {
                        Text(if (reports.isEmpty()) "Пациент пока не сохранил отчёты." else "Все отчёты проверены.")
                    }
                    items(visible, key = { it.key }) { report ->
                        ReportCard(store, report, onReviewed = { revision++ })
                    }
                    item { SecondaryButton("К программе") { tab = "program" } }
                }
            }
        }
        else -> Page(title, name) {
            if (latest == null) Panel { Text("Пациенту пока не назначена программа.") }
            else PlanCard(latest)
            MainButton(if (latest == null) "Создать программу" else "Изменить программу", { tab = "edit" })
            if (plans.size > 1) SecondaryButton("История программ (${plans.size})") { tab = "history" }
            SecondaryButton("Отчёты (${reports.size})") { tab = "reports" }
            val unreviewed = reports.count { it.reviewedAt == null }
            if (unreviewed > 0) Text("Ожидают проверки — $unreviewed")
            if (reports.isNotEmpty()) {
                TherapyHeading("Последний отчёт")
                ReportCard(store, reports.first(), onReviewed = { revision++ })
            }
        }
    }
}

@Composable
private fun PlanCard(plan: Plan) {
    Panel {
        TherapyHeading("Программа с ${plan.start.display()}")
        plan.end?.let { Text("До ${it.display()} включительно") }
        plan.entries.forEach { entry ->
            HorizontalDivider()
            Text(entry.exercise?.title ?: "Упражнение", style = MaterialTheme.typography.titleMedium)
            Text("${entry.days.sorted().joinToString { weekdays[it - 1] }} · ${entry.repetitions} повт. · ${entry.minutes} мин.")
            if (entry.instructions.isNotBlank()) Text(entry.instructions)
        }
    }
}

@Composable
private fun PlanEditor(store: Store, patientId: String, previous: Plan?, cancel: () -> Unit, saved: () -> Unit) {
    val action = rememberStoreAction("Назначаем программу…")
    val initialStart = maxOf(LocalDate.now(), previous?.start ?: LocalDate.now())
    var startText by rememberSaveable { mutableStateOf(initialStart.toString()) }
    var endText by rememberSaveable {
        mutableStateOf(previous?.end?.takeUnless { it.isBefore(initialStart) }?.toString() ?: initialStart.plusDays(6).toString())
    }
    var openEnded by rememberSaveable { mutableStateOf(previous != null && previous.end == null) }
    var filter by rememberSaveable(stateSaver = exerciseFilterSaver) { mutableStateOf(ExerciseFilter()) }
    var editingExercise by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val entries = rememberSaveable(saver = entriesSaver) { mutableStateListOf<PlanEntry>().apply { addAll(previous?.entries.orEmpty()) } }
    val exercises = remember(store, store.snapshotRevision()) { runCatching { store.exercises() }.getOrDefault(emptyList()) }
    val published = remember(exercises) { exercises.associateBy(Exercise::id) }
    val originals = remember(previous) { previous?.entries.orEmpty().mapNotNull { it.exercise }.associateBy { it.id } }
    fun exerciseFor(entry: PlanEntry): Exercise? = entry.exercise
        ?: originals[entry.exerciseId]?.takeIf { entry.selectedVersion == null || it.version == entry.selectedVersion }
        ?: exercises.find { it.id == entry.exerciseId && (entry.selectedVersion == null || it.version == entry.selectedVersion) }
    val selectedEntry = entries.find { it.exerciseId == editingExercise }
    val selected = selectedEntry?.let(::exerciseFor) ?: exercises.find { it.id == editingExercise }
    BackHandler(enabled = selected != null) { editingExercise = null }

    if (selected != null) {
        key(selected.id) {
            EditPlanEntry(selected, selectedEntry, { editingExercise = null }) { entry ->
                val index = entries.indexOfFirst { it.exerciseId == entry.exerciseId }
                if (index == -1) entries.add(entry) else entries[index] = entry
                editingExercise = null
            }
        }
        return
    }

    Page("Конструктор программы", runCatching { store.patient(patientId).name }.getOrNull()) {
        DateControl("Начало", LocalDate.parse(startText), minimum = LocalDate.now()) {
            startText = it.toString()
            if (LocalDate.parse(endText).isBefore(it)) endText = it.plusDays(6).toString()
        }
        LargeChoice(openEnded, "Без даты окончания", { openEnded = !openEnded })
        if (!openEnded) {
            DateControl("Окончание", LocalDate.parse(endText), minimum = LocalDate.parse(startText)) { endText = it.toString() }
        }
        TherapyHeading("Выбрано упражнений — ${entries.size}")
        entries.forEachIndexed { index, entry ->
            key(entry.exerciseId) {
                Panel {
                    val exercise = exerciseFor(entry)
                    val name = exercise?.title ?: "Упражнение"
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Text("${entry.days.sorted().joinToString { weekdays[it - 1] }} · ${entry.repetitions} повт. · ${entry.minutes} мин.")
                    if (entry.instructions.isNotBlank()) Text(entry.instructions)
                    if (exercise != null) SecondaryButton("Изменить расписание") { editingExercise = entry.exerciseId }
                    val latest = published[entry.exerciseId]
                    if (exercise != null && latest != null && latest.version > exercise.version) {
                        Text("В библиотеке есть новая версия упражнения. Расписание и число повторений сохранятся.")
                        SecondaryButton("Обновить инструкцию") {
                            entries[index] = entry.copy(exercise = latest, selectedVersion = null)
                        }
                    } else if (exercise != null && exercise.version != originals[entry.exerciseId]?.version &&
                        entry.exerciseId in originals) {
                        Text("Выбрана версия ${exercise.version}. Чтобы применить её, назначьте программу.",
                            color = MaterialTheme.colorScheme.primary)
                    }
                    SecondaryButton("Убрать из черновика") { entries.remove(entry) }
                }
            }
        }
        TherapyHeading("Добавить из библиотеки")
        ExerciseFilters(filter, { filter = it }, exercises)
        val matches = exercises.filter(filter::accepts).filter { exercise -> entries.none { it.exerciseId == exercise.id } }
        if (matches.isEmpty()) Text("Нет подходящих упражнений для добавления.")
        matches.forEach { exercise ->
            Panel {
                Text(exercise.title, style = MaterialTheme.typography.titleMedium)
                Text(exercise.category + if (exercise.demo) " · тестовая карточка" else "")
                SecondaryButton("Добавить") { editingExercise = exercise.id }
            }
        }
        ErrorLine(error)
        MainButton("Назначить программу", {
            action.run({
                store.savePlan(patientId, entries.toList(), LocalDate.parse(startText), if (openEnded) null else LocalDate.parse(endText))
            }, { saved() }, { error = errorText(it) })
        }, enabled = entries.isNotEmpty())
        SecondaryButton("Отменить", cancel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditPlanEntry(exercise: Exercise, entry: PlanEntry?, cancel: () -> Unit, accept: (PlanEntry) -> Unit) {
    var days by rememberSaveable { mutableIntStateOf(entry?.days?.fold(0) { mask, day -> mask or (1 shl (day - 1)) } ?: 0) }
    var repetitions by rememberSaveable { mutableStateOf((entry?.repetitions ?: exercise.repetitions).toString()) }
    var duration by rememberSaveable { mutableStateOf((entry?.minutes ?: exercise.minutes).toString()) }
    var instructions by rememberSaveable { mutableStateOf(entry?.instructions.orEmpty()) }
    val reps = repetitions.toIntOrNull()?.takeIf { it in 1..1000 }
    val mins = duration.toIntOrNull()?.takeIf { it in 1..300 }
    Page(exercise.title) {
        TherapyHeading("Дни выполнения")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            weekdays.forEachIndexed { index, name ->
                val bit = 1 shl index
                LargeChoice(days and bit != 0, name, { days = days xor bit })
            }
        }
        Field("Повторения", repetitions, { repetitions = it.filter(Char::isDigit).take(4) }, keyboard = KeyboardType.Number)
        Field("Длительность в минутах", duration, { duration = it.filter(Char::isDigit).take(3) }, keyboard = KeyboardType.Number)
        if (reps == null || mins == null) Text("Укажите от 1 до 1000 повторений и от 1 до 300 минут.")
        Field("Индивидуальная инструкция", instructions, { instructions = it.take(3000) }, lines = 3)
        MainButton("Сохранить в программу", {
            val chosenDays = (1..7).filter { days and (1 shl (it - 1)) != 0 }.toSet()
            if (reps != null && mins != null && chosenDays.isNotEmpty()) {
                accept(PlanEntry(exercise.id, chosenDays, reps, mins, instructions.trim(), exercise))
            }
        }, enabled = days != 0 && reps != null && mins != null)
        SecondaryButton("Назад к программе", cancel)
    }
}

@Composable
internal fun ReportCard(store: Store, report: Report, onReviewed: (() -> Unit)? = null, canReview: Boolean = onReviewed != null) {
    val action = rememberStoreAction("Сохраняем проверку…")
    var expanded by rememberSaveable(report.key) { mutableStateOf(false) }
    var editing by rememberSaveable(report.key) { mutableStateOf(false) }
    var quality by rememberSaveable(report.key) { mutableStateOf(report.quality) }
    var reviewNote by rememberSaveable(report.key) { mutableStateOf(report.reviewNote) }
    var error by rememberSaveable(report.key) { mutableStateOf<String?>(null) }
    Panel {
        TherapyHeading(report.exerciseTitle)
        Text(report.date.display())
        Text("Сложность по оценке пациента — ${report.difficulty}")
        if (report.note.isNotBlank()) Text(report.note)
        Text("Качество — ${report.quality?.label ?: "Не оценено"}", style = MaterialTheme.typography.titleMedium)
        report.qualityAt?.let { Text("Оценено ${DateFormats.time(it)}") }
        if (report.quality != null) (report.qualityReviewerName ?: report.qualityReviewer)?.let { Text("Специалист — $it") }
        if (report.rating.isNotBlank()) Text("Прежняя отметка проверки — ${report.rating}")
        if (report.reviewNote.isNotBlank()) Text(report.reviewNote)
        if (report.media != null) {
            SecondaryButton(if (expanded) "Свернуть медиа" else "Открыть фото или видео") { expanded = !expanded }
            if (expanded) SavedMedia(store, report.media, "Фото к отчёту по упражнению «${report.exerciseTitle}»", maxImageHeight = 320.dp)
        }
        if (canReview) {
            if (editing) {
                Choices(ExerciseQuality.entries.map { it.label } + "Не оценено", quality?.label ?: "Не оценено") { choice ->
                    quality = ExerciseQuality.entries.firstOrNull { it.label == choice }
                }
                Field("Комментарий специалиста", reviewNote, { reviewNote = it.take(2000) }, lines = 3)
                ErrorLine(error)
                MainButton("Сохранить проверку", {
                    action.run({ store.reviewQuality(report.patientId, report.key, quality, reviewNote) }, { editing = false; error = null; onReviewed?.invoke() }, { error = errorText(it) })
                }, enabled = quality != null || report.quality != null || reviewNote.isNotBlank() || report.reviewNote.isNotBlank())
                SecondaryButton("Отменить проверку") { editing = false; quality = report.quality; reviewNote = report.reviewNote; error = null }
            } else SecondaryButton(if (report.quality == null) "Оценить качество" else "Изменить оценку или комментарий") {
                quality = report.quality
                reviewNote = report.reviewNote
                editing = true
            }
        }
    }
}

@Composable
fun LibraryScreen(store: Store, onBack: (() -> Unit)? = null) {
    val action = rememberStoreAction("Обновляем библиотеку…")
    var filter by rememberSaveable(stateSaver = exerciseFilterSaver) { mutableStateOf(ExerciseFilter()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val exercises = remember(store, revision, store.snapshotRevision()) { runCatching { store.exercises() }.getOrDefault(emptyList()) }
    val selected = exercises.find { it.id == selectedId }
    val mayEdit = store.role == Role.ADMIN
    BackHandler(enabled = selected != null || editing) {
        if (editing) editing = false else selectedId = null
    }
    if (delete && selected != null && mayEdit) AlertDialog(
        onDismissRequest = { delete = false },
        title = { Text("Удалить упражнение?") },
        text = { Text("В ранее созданных программах сохранится назначенная версия.") },
        confirmButton = {
            TextButton(onClick = {
                delete = false
                action.run({ store.deleteExercise(selected.id) }, {
                    revision++; selectedId = null; error = null
                }, { error = errorText(it) })
            }) { Text("Удалить") }
        },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("Отмена") } }
    )
    when {
        editing && mayEdit -> ExerciseEditor(store, selected, { editing = false }) { id ->
            revision++
            selectedId = id
            editing = false
            error = null
        }
        selected != null -> Page(selected.title, selected.category) {
            fun changePublication(next: Publication) {
                action.run({ store.saveExercise(selected.copy(publication = next)) }, { revision++; error = null }, { error = errorText(it) })
            }
            Panel {
                if (mayEdit) Text("${selected.publication.label} · Версия ${selected.version}")
                if (mayEdit && selected.publication != Publication.PUBLISHED) {
                    MainButton("Опубликовать", { changePublication(Publication.PUBLISHED) })
                }
                ErrorLine(error)
                if (selected.demo) Text("Тестовая карточка для знакомства с приложением.")
                Text("${selected.repetitions} повт. · ${selected.minutes} мин.")
                if (selected.difficulty.isNotBlank()) Text("Сложность — ${selected.difficulty}")
                ExerciseContents(store, selected, showNotes = true)
            }
            if (mayEdit) {
                if (selected.publication == Publication.PUBLISHED && selected.version > 1) {
                    Text("В действующей программе специалист может обновить инструкцию через конструктор.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                MainButton("Редактировать", { editing = true })
                if (selected.publication == Publication.PUBLISHED) {
                    SecondaryButton("Снять с публикации") { changePublication(Publication.WITHDRAWN) }
                }
                SecondaryButton("Удалить упражнение") { delete = true }
            }
            SecondaryButton("К библиотеке") { selectedId = null }
        }
        else -> Page("Библиотека упражнений") {
            if (onBack != null) SecondaryButton("В панель администратора", onBack)
            if (mayEdit) MainButton("Добавить упражнение", { editing = true })
            ExerciseFilters(filter, { filter = it }, exercises)
            val matches = exercises.filter(filter::accepts)
            if (matches.isEmpty()) Panel { Text("Упражнения не найдены.") }
            Column {
                matches.forEach { exercise ->
                    val detail = listOfNotNull(exercise.category, exercise.difficulty.takeIf { it.isNotBlank() },
                        if (mayEdit) exercise.publication.label else null).joinToString(" · ")
                    JournalLink(exercise.title, detail) { selectedId = exercise.id }
                }
            }
        }
    }
}

internal data class ExerciseFilter(
    val query: String = "", val category: String = "", val difficulty: String = "", val equipment: String = "",
) {
    fun accepts(exercise: Exercise): Boolean =
        (category.isEmpty() || exercise.category.equals(category, ignoreCase = true)) &&
            (difficulty.isEmpty() || exercise.difficulty.trim().equals(difficulty, ignoreCase = true)) &&
            exercise.equipment.contains(equipment.trim(), ignoreCase = true) &&
            (exercise.title.contains(query.trim(), ignoreCase = true) || exercise.description.contains(query.trim(), ignoreCase = true))
}

private val exerciseFilterSaver = listSaver<ExerciseFilter, String>(
    save = { listOf(it.query, it.category, it.difficulty, it.equipment) },
    restore = { ExerciseFilter(it[0], it[1], it[2], it[3]) },
)

@Composable
private fun ExerciseFilters(filter: ExerciseFilter, change: (ExerciseFilter) -> Unit, exercises: List<Exercise>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Field("Поиск упражнений", filter.query, { change(filter.copy(query = it)) })
    val active = listOf(filter.category, filter.difficulty, filter.equipment.trim()).filter(String::isNotEmpty)
    TextButton(onClick = { expanded = !expanded }) {
        Text(when {
            expanded -> "Свернуть фильтры"
            active.isEmpty() -> "Фильтры"
            else -> "Фильтры: ${active.joinToString()}"
        })
    }
    if (expanded) {
        val categories = exercises.map { it.category }.filter(String::isNotBlank).distinct().sorted()
        if (categories.isNotEmpty()) {
            Text("Категория", style = MaterialTheme.typography.titleMedium)
            Choices(categories, filter.category) { change(filter.copy(category = if (it == filter.category) "" else it)) }
        }
        val levels = exercises.map { it.difficulty.trim() }.filter(String::isNotBlank)
            .distinctBy { it.lowercase() }.sorted()
        if (levels.isNotEmpty()) {
            Text("Сложность", style = MaterialTheme.typography.titleMedium)
            Choices(levels, filter.difficulty) { change(filter.copy(difficulty = if (it == filter.difficulty) "" else it)) }
        }
        Field("Инвентарь", filter.equipment, { change(filter.copy(equipment = it)) }, placeholder = "Например, полотенце")
        if (active.isNotEmpty()) TextButton(onClick = { change(ExerciseFilter(query = filter.query)) }) { Text("Сбросить фильтры") }
    }
}

@Composable
private fun ExerciseContents(store: Store, exercise: Exercise, showNotes: Boolean) {
    exercise.video?.let { SavedMedia(store, it, "Фото к инструкции «${exercise.title}»") }
    if (exercise.description.isNotBlank()) Text(exercise.description)
    if (exercise.equipment.isNotBlank()) Text("Инвентарь: ${exercise.equipment}")
    if (exercise.steps.isNotBlank()) {
        TherapyHeading("Пошаговая инструкция")
        Text(exercise.steps)
    }
    if (showNotes && exercise.notes.isNotBlank()) {
        TherapyHeading("Примечания и ограничения")
        Text(exercise.notes)
    }
}

@Composable
private fun ExerciseEditor(store: Store, existing: Exercise?, cancel: () -> Unit, saved: (String) -> Unit) {
    val action = rememberStoreAction()
    val context = androidx.compose.ui.platform.LocalContext.current
    var categories by remember(store, store.snapshotRevision()) {
        mutableStateOf(runCatching { store.libraryCategories() }.getOrDefault(emptyList()))
    }
    var newCategory by rememberSaveable { mutableStateOf("") }
    var categoryError by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(existing?.category ?: categories.firstOrNull().orEmpty()) }
    var description by rememberSaveable { mutableStateOf(existing?.description.orEmpty()) }
    var steps by rememberSaveable { mutableStateOf(existing?.steps.orEmpty()) }
    var equipment by rememberSaveable { mutableStateOf(existing?.equipment.orEmpty()) }
    var difficulty by rememberSaveable { mutableStateOf(existing?.difficulty.orEmpty()) }
    var minutes by rememberSaveable { mutableStateOf((existing?.minutes ?: 1).toString()) }
    var repetitions by rememberSaveable { mutableStateOf((existing?.repetitions ?: 1).toString()) }
    var notes by rememberSaveable { mutableStateOf(existing?.notes.orEmpty()) }
    val originalAttachment by rememberSaveable(existing?.id) { mutableStateOf(existing?.video) }
    var attachment by rememberSaveable { mutableStateOf(originalAttachment) }
    var mediaBusy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val parsedMinutes = minutes.ifBlank { "1" }.toIntOrNull()?.takeIf { it in 1..300 }
    val parsedReps = repetitions.ifBlank { "1" }.toIntOrNull()?.takeIf { it in 1..1000 }
    val missing = when {
        name.isBlank() -> "Введите название упражнения."
        categories.isEmpty() -> "Добавьте первую категорию в начале формы."
        category !in categories -> "Выберите категорию."
        parsedReps == null -> "Укажите от 1 до 1000 повторений."
        parsedMinutes == null -> "Укажите длительность от 1 до 300 минут."
        else -> null
    }
    val canSave = missing == null && !mediaBusy
    fun save(publication: Publication) {
        if (parsedMinutes != null && parsedReps != null) {
            val id = existing?.id ?: UUID.randomUUID().toString()
            val update = Exercise(id, name.trim(), category.trim(), description.trim(), steps.trim(), equipment.trim(),
                difficulty.trim(), parsedMinutes, parsedReps, notes.trim(), attachment, existing?.demo ?: false,
                publication, existing?.version ?: 1)
            action.run({ store.saveExercise(update) }, { saved(id) }, { error = errorText(it) })
        }
    }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    fun requestClose() {
        if (mediaBusy) return
        val changed = attachment != originalAttachment || name != existing?.title.orEmpty() ||
            category != (existing?.category ?: categories.firstOrNull().orEmpty()) ||
            (categories.isEmpty() && newCategory.isNotBlank()) || description != existing?.description.orEmpty() ||
            steps != existing?.steps.orEmpty() || equipment != existing?.equipment.orEmpty() ||
            difficulty != existing?.difficulty.orEmpty() || notes != existing?.notes.orEmpty() ||
            minutes != (existing?.minutes ?: 1).toString() || repetitions != (existing?.repetitions ?: 1).toString()
        if (changed) confirmDiscard = true else cancel()
    }
    BackHandler(onBack = ::requestClose)
    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Выйти без сохранения?") },
        text = {
            Text(if (attachment != null && attachment != originalAttachment)
                "Изменения и новое вложение будут потеряны. Исходный файл останется у вас."
            else "Изменения в упражнении будут потеряны.")
        },
        confirmButton = {
            TextButton(onClick = {
                attachment?.takeUnless { it == originalAttachment }?.let { discardDraftMedia(context, it, library = true) }
                cancel()
            }) { Text("Выйти без сохранения") }
        },
        dismissButton = {
            TextButton(onClick = { confirmDiscard = false }) { Text("Продолжить редактирование") }
        }
    )
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            Page(if (existing == null) "Новое упражнение" else "Редактирование упражнения") {
                Field("Название", name, { name = it.take(120) })
                if (categories.isEmpty()) {
                    Field("Новая категория", newCategory, { newCategory = it.take(100); categoryError = null })
                    ErrorLine(categoryError)
                    MainButton("Добавить категорию", {
                        action.run({ store.saveLibraryCategory(null, newCategory) }, {
                            categories = runCatching { store.libraryCategories() }.getOrDefault(categories)
                            category = newCategory.trim()
                            categoryError = null
                        }, { categoryError = errorText(it) })
                    }, enabled = newCategory.isNotBlank())
                } else {
                    Text("Категория", style = MaterialTheme.typography.titleMedium)
                    Choices(categories, category) { category = it }
                }
                MediaField(store, attachment, { attachment = it; error = null }, onBusy = { mediaBusy = it },
                    committedName = originalAttachment, library = true)
                Field("Описание", description, { description = it.take(1000) }, lines = 2)
                Field("Пошаговая инструкция", steps, { steps = it.take(3000) }, lines = 4)
                Field("Инвентарь", equipment, { equipment = it.take(500) })
                Field("Сложность", difficulty, { difficulty = it.take(80) })
                Field("Повторения", repetitions, { repetitions = it.filter(Char::isDigit).take(4) }, keyboard = KeyboardType.Number,
                    placeholder = "По умолчанию 1")
                Field("Продолжительность в минутах", minutes, { minutes = it.filter(Char::isDigit).take(3) }, keyboard = KeyboardType.Number,
                    placeholder = "По умолчанию 1")
                Field("Предупреждения и ограничения", notes, { notes = it.take(2000) }, lines = 3)
                OutlinedButton(onClick = { save(Publication.DRAFT) }, enabled = canSave, modifier = Modifier.fillMaxWidth()) {
                    Text(if (existing?.publication == Publication.PUBLISHED) "Снять с публикации и сохранить черновик" else "Сохранить черновик")
                }
                if (!mediaBusy) SecondaryButton("Отменить", ::requestClose)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ErrorLine(error)
            if (missing != null) Text(missing, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            MainButton(if (existing?.publication == Publication.PUBLISHED) "Сохранить опубликованную версию" else "Опубликовать", {
                save(Publication.PUBLISHED)
            }, enabled = canSave)
        }
    }
}

@Composable
private fun DateControl(label: String, date: LocalDate, minimum: LocalDate? = null, change: (LocalDate) -> Unit) {
    val context = LocalContext.current
    SecondaryButton("$label · ${date.display()}") {
        DatePickerDialog(context, { _, year, month, day -> change(LocalDate.of(year, month + 1, day)) },
            date.year, date.monthValue - 1, date.dayOfMonth).apply {
            if (minimum != null) datePicker.minDate = minimum.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.show()
    }
}
