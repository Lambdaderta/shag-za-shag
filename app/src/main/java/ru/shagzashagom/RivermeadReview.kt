package ru.shagzashagom

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal fun Assessment.answerLabel(id: Int): String {
    val value = scores[id]
    return when {
        value != null -> rivermeadAnswer(value)
        confirmed -> "Без оценки"
        id in unavailable -> "Не могу ответить"
        else -> "Нет ответа"
    }
}

@Composable
internal fun SurveyAnswer(source: Assessment, item: AssessmentItem) {
    val author = if (source.role == Role.REPRESENTATIVE) "Ответ представителя" else "Ответ пациента"
    Text("$author · ${source.answerLabel(item.id)}", style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary)
    source.aids[item.id]?.takeIf { it.isNotBlank() }?.let {
        Text("Приспособления по анкете — $it", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun RivermeadReview(
    store: Store, patientId: String, patientName: String, catalog: AssessmentCatalog,
    source: Assessment?, onSaved: (Assessment) -> Unit,
) {
    val action = rememberStoreAction("Сохраняем оценку…")
    var scores by rememberSaveable { mutableStateOf(IntArray(catalog.items.size)) }
    var aids by rememberSaveable { mutableStateOf(Array(catalog.items.size) { "" }) }
    var cannotConduct by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    var conclusion by rememberSaveable { mutableStateOf("") }
    var verified by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var rules by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val count = if (cannotConduct) 0 else scores.count { it > 0 }
    val complete = count == catalog.items.size
    val result = if (complete) "Итог — ${scores.sum()} из 93" else "Оценено $count из ${catalog.items.size}"
    val summaryVisible by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.key == "summary" } } }

    fun submit() {
        val points = mutableMapOf<Int, Int>()
        val devices = mutableMapOf<Int, String>()
        val unavailable = mutableSetOf<Int>()
        if (!cannotConduct) catalog.items.forEachIndexed { index, item ->
            val score = scores[index]
            if (score > 0) points[item.id] = score
            if (score < 0) unavailable.add(item.id)
            val device = aids[index].trim()
            if (device.isNotEmpty()) devices[item.id] = device
        }
        action.run({
            store.saveAssessment(patientId, points, devices, if (complete) "" else reason.trim(),
                confirmed = true, sourceId = source?.id, unavailable = unavailable,
                templateId = catalog.id, templateVersion = catalog.version, conclusion = conclusion.trim())
        }, onSaved, { error = errorText(it) })
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Сохранить оценку?") },
        text = {
            Text(when {
                complete -> "$patientName. $result."
                cannotConduct -> "Оценка не проводилась. Сохраним причину и заключение."
                else -> "$result. Запись сохранится без общего балла."
            })
        },
        confirmButton = { TextButton(onClick = { confirm = false; submit() }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Вернуться") } },
    )

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(state = list, modifier = Modifier.widthIn(max = 660.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp)) {
            item(key = "heading") {
                Text("Оценка Ривермид", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                Text(patientName, style = MaterialTheme.typography.titleMedium)
                if (source != null) Text("Опрос от ${DateFormats.time(source.createdAt)}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { rules = !rules }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                    Text(if (rules) "Свернуть правила" else "Правила проведения")
                }
                if (rules) Text(catalog.instructions, style = MaterialTheme.typography.bodyMedium)
                ReviewCheck("Оценку провести невозможно", cannotConduct) {
                    cannotConduct = it
                    verified = false
                    error = null
                }
            }
            if (!cannotConduct) itemsIndexed(catalog.items, key = { _, item -> item.id }) { index, item ->
                if (catalog.items.getOrNull(index - 1)?.section != item.section) {
                    Text(item.section, Modifier.padding(top = 12.dp, bottom = 6.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge)
                }
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${item.id}. ${item.text}")
                    if (source != null) SurveyAnswer(source, item)
                    ReviewFields(item.id, scores[index], aids[index], changeScore = { score ->
                        scores = scores.copyOf().also { it[index] = score }
                        verified = false
                        error = null
                    }, changeAid = { value ->
                        aids = aids.copyOf().also { it[index] = value.take(250) }
                    })
                }
            }
            item(key = "summary") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HorizontalDivider()
                    Text(if (cannotConduct) "Оценка не проводилась" else result,
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (!complete) {
                        if (!cannotConduct) Text("Когда вы оцените все пункты, приложение сложит ваши баллы. Итог — от 31 до 93.",
                            style = MaterialTheme.typography.bodyMedium)
                        Field("Причина отсутствия полной оценки", reason, {
                            reason = it.take(1600)
                            error = null
                        }, lines = 2)
                    }
                    Field("Заключение специалиста", conclusion, { conclusion = it.take(2000) }, lines = 3)
                    if (!cannotConduct) ReviewCheck("Я провёл оценивание по методике", verified) {
                        verified = it
                        error = null
                    }
                    ErrorLine(error)
                    MainButton("Сохранить оценку", {
                        when {
                            !complete && reason.isBlank() -> error = "Укажите причину отсутствия полной оценки."
                            !cannotConduct && !verified -> error = "Подтвердите проведение оценки по методике."
                            else -> confirm = true
                        }
                    })
                    val firstMissing = scores.indexOfFirst { it == 0 }
                    if (!cannotConduct && firstMissing >= 0) {
                        SecondaryButton("К пункту ${firstMissing + 1} без оценки") {
                            scope.launch { list.scrollToItem(firstMissing + 1) }
                        }
                    }
                }
            }
        }
        if (!cannotConduct && !summaryVisible) {
            HorizontalDivider()
            Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(result, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Button(onClick = { scope.launch { list.scrollToItem(catalog.items.size + 1) } },
                    shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("К итогу")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ReviewFields(id: Int, score: Int, aid: String, changeScore: (Int) -> Unit, changeAid: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var editAid by rememberSaveable { mutableStateOf(aid.isNotEmpty()) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Box {
            OutlinedButton(onClick = { menu = true }, shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp).testTag("review-score-$id")) {
                val label = when {
                    score > 0 -> "Моя оценка · ${rivermeadAnswer(score)}"
                    score < 0 -> "Без оценки"
                    else -> "Выставить балл"
                }
                Text(label, Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = menu)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (value in listOf(1, 2, 3, -1)) {
                    DropdownMenuItem(text = { Text(if (value < 0) "Без оценки" else rivermeadAnswer(value)) },
                        onClick = { changeScore(value); menu = false })
                }
            }
        }
        TextButton(onClick = { editAid = !editAid }, contentPadding = PaddingValues(horizontal = 2.dp)) {
            Text(if (editAid) "Свернуть поле" else "Приспособления")
        }
    }
    if (editAid) Field("Приспособления, пункт $id", aid, changeAid, placeholder = "Если используются")
    else if (aid.isNotBlank()) Text(aid, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ReviewCheck(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, role = SemanticRole.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label)
    }
}
