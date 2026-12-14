package ru.shagzashagom

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class AssessmentItem(val id: Int, val section: String, val text: String)
internal data class AssessmentCatalog(
    val id: String, val version: Int, val title: String, val instructions: String, val items: List<AssessmentItem>
)

internal fun rivermeadAnswer(score: Int) = "$score — ${shortAnswer(score)}"

private fun shortAnswer(score: Int) = when (score) {
    1 -> "Нужна помощь"
    2 -> "Нужен присмотр или подсказка"
    3 -> "Самостоятельно"
    else -> "Пункт не оценён"
}

internal fun readCatalog(context: Context, file: String = "rivermead.json"): AssessmentCatalog {
    val data = context.assets.open(file).bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    val entries = data.getJSONArray("items")
    val items = List(entries.length()) { index ->
        val entry = entries.getJSONObject(index)
        AssessmentItem(entry.getInt("id"), entry.getString("section"), entry.getString("text"))
    }
    require(items.isNotEmpty() && items.distinctBy { it.id }.size == items.size)
    return AssessmentCatalog(data.getString("id"), data.getInt("version"), data.getString("title"), data.getString("instructions"), items)
}

@Composable
internal fun AssessmentScreen(store: Store, patientId: String, role: Role, onSaved: () -> Unit) {
    val context = LocalContext.current
    val catalog = remember { runCatching { readCatalog(context) }.getOrNull() }
    if (catalog == null) {
        Page("Опрос недоступен") { ErrorLine("Не удалось открыть каталог методики.") }
        return
    }
    var mode by rememberSaveable(patientId) { mutableStateOf("history") }
    var chosen by rememberSaveable(patientId) { mutableStateOf<String?>(null) }
    var feedback by rememberSaveable(patientId) { mutableStateOf<String?>(null) }
    val snapshot = store.snapshotRevision()
    val stored = remember(store, mode, patientId, feedback, snapshot) { runCatching { store.assessments(patientId) } }
    val records = stored.getOrNull()?.filter { it.templateId == catalog.id }
    if (records == null) {
        JournalReadStatus("Опрос недоступен", stored.exceptionOrNull())
        return
    }
    val selected = records.firstOrNull { it.id == chosen }
    val specialist = role == Role.SPECIALIST

    val reviews = records.filter { it.confirmed && it.sourceId != null }.associateBy { it.sourceId }
    val pending = records.filter { !it.confirmed && it.id !in reviews && it.templateVersion == catalog.version }
    val patientName = remember(store, patientId, snapshot) { runCatching { store.patient(patientId).name }.getOrDefault("") }

    fun history() {
        mode = "history"
        chosen = null
    }
    BackHandler(mode != "history", onBack = ::history)
    if (mode == "form") {
        if (specialist) {
            if (chosen != null && (selected == null || selected.confirmed || selected.templateVersion != catalog.version)) {
                Page("Опрос недоступен") { SecondaryButton("К истории", ::history) }
                return
            }
            key(patientId, chosen) {
                RivermeadReview(store, patientId, patientName, catalog, selected) { saved ->
                    chosen = saved.id
                    mode = "detail"
                }
            }
        } else {
            PatientSurvey(store, patientId, catalog, onSaved = {
                history()
                feedback = if (store.isOnline) "Ответы сохранены в вашем дневнике." else "Предварительный опрос сохранён на устройстве."
                onSaved()
            }, onBack = ::history)
        }
        return
    }
    if (mode == "detail" && selected != null) {
        val review = if (selected.confirmed) selected else reviews[selected.id]
        val survey = if (selected.confirmed) records.firstOrNull { it.id == selected.sourceId } else selected
        val result = review ?: selected
        val previous = records.dropWhile { it.id != result.id }.drop(1).firstOrNull {
            it.confirmed && it.total != null && it.templateVersion == result.templateVersion
        }
        Page(if (review == null) "Ответы на опрос" else "Оценка Ривермид", patientName) {
            SecondaryButton("К истории", ::history)
            Panel {
                survey?.let { Text("Опрос от ${DateFormats.time(it.createdAt)}") }
                if (review != null) {
                    Text("Оценка от ${DateFormats.time(review.createdAt)}")
                    val total = review.total
                    Text(if (total != null) "Итог — $total из 93" else "Без общего балла",
                        style = MaterialTheme.typography.titleLarge)
                    val previousTotal = previous?.total
                    if (total != null && previousTotal != null) {
                        val delta = total - previousTotal
                        val change = if (delta > 0) "+$delta" else delta.toString()
                        Text("Предыдущая оценка — $previousTotal из 93. Изменение — $change.")
                    }
                    if (review.reason.isNotBlank()) Text("Причина неполной оценки — ${review.reason}")
                    if (review.conclusion.isNotBlank()) {
                        Text("Заключение специалиста", style = MaterialTheme.typography.titleMedium)
                        Text(review.conclusion)
                    }
                } else Text("Опрос ожидает оценки специалиста.")
            }
            if (specialist && selected in pending) MainButton("Оценить ответы", { mode = "form" })
            for ((section, items) in catalog.items.groupBy { it.section }) {
                Text(section, style = MaterialTheme.typography.titleLarge)
                for (item in items) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        HorizontalDivider(Modifier.padding(bottom = 6.dp))
                        Text("${item.id}. ${item.text}")
                        if (survey != null) SurveyAnswer(survey, item)
                        if (review != null) {
                            Text("Оценка специалиста · ${review.answerLabel(item.id)}",
                                style = MaterialTheme.typography.titleMedium)
                            val score = review.scores[item.id]
                            if (score != null) previous?.scores?.get(item.id)?.takeIf { it != score }?.let {
                                Text("Ранее · ${rivermeadAnswer(it)}", style = MaterialTheme.typography.bodyMedium)
                            }
                            review.aids[item.id]?.takeIf(String::isNotBlank)?.let {
                                Text("Приспособления по оценке специалиста — $it", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
        return
    }
    Page(if (specialist) "Результаты тестирования" else "Опрос Ривермид",
        if (specialist) patientName else catalog.title) {
        feedback?.let { Text(it, color = MaterialTheme.colorScheme.secondary) }
        Panel {
            if (specialist) {
                val survey = pending.firstOrNull() ?: records.firstOrNull { !it.confirmed }
                Text("Ривермид", style = MaterialTheme.typography.titleLarge)
                if (survey != null) {
                    val waiting = survey in pending
                    Text(if (waiting) "На проверку · ${DateFormats.time(survey.createdAt)}"
                        else "Последний опрос · ${DateFormats.time(survey.createdAt)}")
                    MainButton(if (waiting) "Оценить ответы" else "Ответы и оценка", {
                        chosen = survey.id
                        mode = if (waiting) "form" else "detail"
                    })
                } else Text("Пациент ещё не заполнял опрос.")
                SecondaryButton("Новая оценка без опроса") { chosen = null; mode = "form" }
            } else {
                Text("Предварительный опрос", style = MaterialTheme.typography.titleLarge)
                Text("Ответьте о привычной активности. Выполнять описанные действия для опроса не нужно.")
                MainButton("Заполнить опрос", { mode = "form" })
            }
        }
        val baseline = records.lastOrNull { it.confirmed && it.total != null && it.templateVersion == catalog.version }
            ?: records.lastOrNull { !it.confirmed && it.templateVersion == catalog.version }
        if (baseline != null) {
            Panel {
                Text("Базовый профиль", style = MaterialTheme.typography.titleLarge)
                Text(if (baseline.confirmed) "Первая полная оценка · ${DateFormats.time(baseline.createdAt)}"
                    else "Первичный опрос · ожидает полной оценки специалиста",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (score in 3 downTo 1) Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(shortAnswer(score), Modifier.weight(1f))
                    Text(baseline.scores.values.count { it == score }.toString())
                }
                val missing = catalog.items.size - baseline.scores.size
                if (missing > 0) Text("Без оценки: $missing")
                SecondaryButton("Посмотреть ответы") { chosen = baseline.id; mode = "detail" }
            }
        }
        if (specialist) RetestSettings(store, patientId)
        Text("История", style = MaterialTheme.typography.titleLarge)
        if (records.isEmpty()) Text("Здесь появятся предварительные опросы и оценки специалиста.")
        records.forEach { row ->
            Panel {
                val reviewed = row.id in reviews
                Text(when {
                    row.confirmed && row.total != null -> "Итоговая оценка · ${row.total} баллов"
                    row.confirmed -> "Оценка без общего балла"
                    reviewed -> "Предварительный опрос · рассмотрен"
                    else -> "Предварительный опрос · ожидает специалиста"
                }, style = MaterialTheme.typography.titleMedium)
                Text(DateFormats.time(row.createdAt))
                SecondaryButton("Открыть запись") { chosen = row.id; mode = "detail" }
                if (specialist && row in pending) {
                    MainButton("Оценить этот опрос", { chosen = row.id; mode = "form" })
                }
            }
        }
    }
}

@Composable
private fun RetestSettings(store: Store, patientId: String) {
    val action = rememberStoreAction("Сохраняем интервал…")
    val scheduled = remember(store, patientId, store.snapshotRevision()) { runCatching { store.patient(patientId).retestDays }.getOrNull() }
    var savedInterval by remember(patientId, scheduled) { mutableStateOf(scheduled) }
    var draftDays by rememberSaveable(patientId) { mutableStateOf<String?>(null) }
    val days = draftDays ?: savedInterval?.toString().orEmpty()
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Panel {
        Text("Повторная оценка", style = MaterialTheme.typography.titleLarge)
        runCatching { store.nextRetest(patientId) }.getOrNull()?.let { Text("Следующая дата: ${it.format(DateFormats.short)}") }
        Field("Интервал в днях", days, { draftDays = it.take(3) }, keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
        Text("Введите 0, чтобы отключить повторную оценку по расписанию.")
        ErrorLine(error)
        status?.let { Text(it) }
        SecondaryButton("Сохранить интервал") {
            val interval = days.toIntOrNull()
            if (interval == null || interval !in 0..365) {
                error = "Введите число от 0 до 365."
                status = null
            } else action.run({ store.saveRetest(patientId, interval) }, {
                savedInterval = interval
                draftDays = null
                error = null
                status = "Интервал сохранён."
            }, { status = null; error = errorText(it) })
        }
    }
}

@Composable
private fun PatientSurvey(
    store: Store, patientId: String, catalog: AssessmentCatalog, onSaved: () -> Unit, onBack: () -> Unit,
) {
    val action = rememberStoreAction("Отправляем ответы…")
    var step by rememberSaveable { mutableIntStateOf(0) }
    var scores by rememberSaveable { mutableStateOf(IntArray(catalog.items.size)) }
    var aids by rememberSaveable { mutableStateOf(Array(catalog.items.size) { "" }) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(step > 0) { step--; error = null }
    val item = catalog.items[step]
    val last = step == catalog.items.lastIndex
    val options = listOf(
        1 to "Нужна помощь", 2 to "Нужен присмотр или подсказки",
        3 to "Справляюсь самостоятельно", -1 to "Не могу ответить"
    )
    fun advance() {
        if (scores[step] == 0) {
            error = "Выберите ответ или «Не могу ответить»."
            return
        }
        if (!last) {
            error = null
            step++
            return
        }
        val numeric = catalog.items.mapIndexedNotNull { index, question ->
            scores[index].takeIf { it > 0 }?.let { question.id to it }
        }.toMap()
        val devices = catalog.items.mapIndexedNotNull { index, question ->
            aids[index].trim().takeIf { it.isNotEmpty() }?.let { question.id to it }
        }.toMap()
        val unavailable = catalog.items.mapIndexedNotNull { index, question ->
            question.id.takeIf { scores[index] < 0 }
        }.toSet()
        action.run({
            store.saveAssessment(patientId, numeric, devices, "", confirmed = false, unavailable = unavailable,
                templateId = catalog.id, templateVersion = catalog.version)
        }, { onSaved() }, { error = errorText(it) })
    }
    key(step) {
        Page("Предварительный опрос") {
            Text("Пункт ${step + 1} из ${catalog.items.size} · ${item.section}", style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(progress = { scores.count { it != 0 }.toFloat() / catalog.items.size }, modifier = Modifier.fillMaxWidth())
            if (step == 0) Text("Ответьте о привычной активности. Пробовать описанные действия для заполнения не нужно.")
            Panel {
                Text(item.text, style = MaterialTheme.typography.titleLarge)
                Column(Modifier.selectableGroup()) {
                    for ((value, label) in options) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .selectable(scores[step] == value, role = SemanticRole.RadioButton) {
                                    scores = scores.copyOf().also { it[step] = value }
                                    error = null
                                }.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = scores[step] == value, onClick = null)
                            Text(label)
                        }
                    }
                }
                Field("Вспомогательные приспособления", aids[step], { entered ->
                    aids = aids.copyOf().also { it[step] = entered.take(250) }
                }, placeholder = "Если используются")
            }
            ErrorLine(error)
            MainButton(if (last) "Отправить предварительный опрос" else "Следующий пункт", ::advance)
            if (step > 0) SecondaryButton("Предыдущий пункт") { error = null; step-- }
            SecondaryButton("К истории оценок", onBack)
        }
    }
}

@Composable
internal fun RivermeadProgress(store: Store, patientId: String) {
    val context = LocalContext.current
    val catalog = remember { runCatching { readCatalog(context) }.getOrNull() }
    val groups = remember(store, patientId, store.snapshotRevision()) {
        runCatching { store.assessments(patientId) }.getOrDefault(emptyList()).filter { it.confirmed && it.total != null }
            .groupBy { it.templateId to it.templateVersion }.mapValues { (_, rows) -> rows.sortedBy { it.createdAt } }
    }
    Text("Оценки Ривермид", style = MaterialTheme.typography.titleLarge)
    if (groups.isEmpty()) Text("Здесь появятся подтверждённые специалистом оценки с общим баллом.")
    groups.forEach { (definition, measurements) ->
        val first = measurements.first()
        val last = measurements.last()
        val definitionMatches = catalog?.id == definition.first && catalog.version == definition.second
        Panel {
            Text("Версия ${definition.second}", style = MaterialTheme.typography.titleMedium)
            if (measurements.size > 1) {
                Trend(measurements.mapNotNull { it.total })
                Text("Первый результат: ${first.total} · ${DateFormats.time(first.createdAt)}")
                Text("Последний: ${last.total} · ${DateFormats.time(last.createdAt)}")
                val delta = last.total!! - first.total!!
                Text("Изменение: ${if (delta > 0) "+$delta" else delta.toString()}")
            } else Text("Первый результат: ${first.total} баллов · ${DateFormats.time(first.createdAt)}")
            if (definitionMatches) {
                val sections = catalog.items.groupBy { it.section }
                for ((name, items) in sections) {
                    Text("$name: ${items.sumOf { last.scores[it.id] ?: 0 }} баллов",
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (first != last) {
                    val changed = catalog.items.filter { first.scores[it.id] != last.scores[it.id] }
                    if (changed.isEmpty()) Text("Оценки отдельных пунктов совпадают.")
                    for (item in changed) {
                        Text("${item.id}. ${item.text}\n${first.answerLabel(item.id)} → ${last.answerLabel(item.id)}")
                    }
                }
            }
            Text("Измерения по датам", style = MaterialTheme.typography.titleMedium)
            measurements.asReversed().forEach { Text("${DateFormats.time(it.createdAt)} · ${it.total} баллов") }
        }
    }
}

@Composable
private fun Trend(values: List<Int>) {
    val stroke = MaterialTheme.colorScheme.secondary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val label = values.joinToString(prefix = "График оценок по времени: ", separator = ", ")
    Canvas(Modifier.fillMaxWidth().height(108.dp).semantics { contentDescription = label }) {
        val left = 8.dp.toPx()
        val top = 10.dp.toPx()
        val width = size.width - 2 * left
        val height = size.height - 2 * top
        for (index in 0..2) {
            val y = top + height * index / 2
            drawLine(grid, Offset(left, y), Offset(left + width, y), 1.dp.toPx())
        }
        val points = values.mapIndexed { index, value ->
            Offset(left + width * index / (values.size - 1), top + height * (93 - value) / 62)
        }
        points.zipWithNext().forEach { (from, to) -> drawLine(stroke, from, to, 3.dp.toPx()) }
        points.forEach { drawCircle(stroke, 4.dp.toPx(), it) }
    }
}
