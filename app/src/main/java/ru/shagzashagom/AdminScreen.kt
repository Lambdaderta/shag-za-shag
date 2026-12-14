package ru.shagzashagom

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun AdminScreen(store: Store, logout: () -> Unit) {
    var page by rememberSaveable { mutableStateOf("home") }
    fun back() { page = "home" }
    BackHandler(page != "home", onBack = ::back)
    when (page) {
        "applications" -> ApplicationsPanel(store, ::back)
        "accounts" -> SpecialistAccountsPanel(store, ::back)
        "library" -> LibraryScreen(store, onBack = ::back)
        "categories" -> CategoriesPanel(store, ::back)
        "appearance" -> Page("Настройки") {
            SecondaryButton("В панель администратора", ::back)
            AppearancePanel()
        }
        "audit" -> Page("История действий") {
            SecondaryButton("В панель администратора", ::back)
            val entries = remember(store, store.snapshotRevision()) { runCatching { store.administrativeHistory() }.getOrDefault(emptyList()) }
            if (entries.isEmpty()) Text("Действий пока нет.")
            for (entry in entries) Panel {
                Text(entry.text)
                Text("${DateFormats.time(entry.timestamp)} · ${entry.actor}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        else -> Page("Панель администратора", if (store.isDemo) "Учебные заявки и библиотека" else "Заявки специалистов и библиотека упражнений") {
            MainButton("Заявки специалистов", { page = "applications" })
            SecondaryButton("Аккаунты специалистов") { page = "accounts" }
            SecondaryButton("Библиотека упражнений") { page = "library" }
            SecondaryButton("Категории библиотеки") { page = "categories" }
            SecondaryButton("История действий") { page = "audit" }
            SecondaryButton("Настройки оформления") { page = "appearance" }
            SecondaryButton(if (store.isDemo) "Сменить роль" else "Выйти из аккаунта", logout)
        }
    }
}

@Composable
private fun ApplicationsPanel(store: Store, back: () -> Unit) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val applications = remember(store, revision, store.snapshotRevision()) { runCatching { store.applications() }.getOrDefault(emptyList()) }
    val selected = applications.firstOrNull { it.id == selectedId }
    BackHandler(selected != null) { selectedId = null }
    if (selected != null) key(selected.id) {
        ApplicationReview(store, selected, { selectedId = null }) { revision++ }
    } else Page("Заявки специалистов") {
        SecondaryButton("В панель администратора", back)
        if (applications.isEmpty()) Text("Заявок пока нет.")
        for (application in applications) Panel {
            Text(application.name, style = MaterialTheme.typography.titleLarge)
            Text(application.specialty)
            Text(if (application.activated) "Аккаунт активирован" else application.status.label)
            SecondaryButton("Открыть заявку") { selectedId = application.id }
        }
    }
}

@Composable
private fun ApplicationReview(store: Store, application: SpecialistApplication, back: () -> Unit, reload: () -> Unit) {
    val action = rememberStoreAction("Сохраняем решение…")
    val context = LocalContext.current
    var showDocument by rememberSaveable { mutableStateOf(false) }
    var draftFeedback by rememberSaveable { mutableStateOf<String?>(null) }
    val feedback = draftFeedback ?: application.feedback
    var code by remember { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var decision by rememberSaveable { mutableStateOf<ApplicationStatus?>(null) }
    val proposed = decision
    if (proposed != null) {
        AlertDialog(
            onDismissRequest = { decision = null },
            title = { Text(proposed.label) },
            text = { Text(if (proposed == ApplicationStatus.APPROVED) "Подтвердите, что вы проверили документ и квалификацию специалиста."
                else "Решение и ваш комментарий будут видны заявителю по номеру заявки.") },
            confirmButton = {
                TextButton(onClick = {
                    decision = null
                    code = null
                    action.run({
                        store.decideApplication(application.id, proposed, feedback)
                        if (proposed == ApplicationStatus.APPROVED) store.issueSpecialistCode(application.id) else null
                    }, { issued -> code = issued; draftFeedback = null; error = null; reload() }, { error = errorText(it); reload() })
                }) { Text("Подтвердить") }
            },
            dismissButton = { TextButton(onClick = { decision = null }) { Text("Отмена") } }
        )
    }
    Page(application.name, application.status.label) {
        SecondaryButton("К списку заявок", back)
        Panel {
            Text("Логин: ${application.login}")
            Text("Контакт: ${application.contact}")
            Text("Специальность: ${application.specialty}")
            Text("Образование: ${application.education}")
            if (application.notes.isNotBlank()) Text(application.notes)
            SecondaryButton(if (showDocument) "Скрыть документ" else "Открыть документ") { showDocument = !showDocument }
            if (showDocument) {
                val document = key(store, application.id, application.document) {
                    produceState<Result<java.io.File>?>(null) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { store.applicationDocument(application.id) }
                        }
                    }.value
                }
                if (document == null) CircularProgressIndicator()
                document?.getOrNull()?.let { CredentialPreview(it) }
                document?.exceptionOrNull()?.let { ErrorLine(errorText(it)) }
            }
        }
        ErrorLine(error)
        if (application.activated) {
            Text("Аккаунт активирован. Статус доступа меняется в разделе аккаунтов.")
        } else {
            Field("Комментарий для заявителя", feedback, { draftFeedback = it.take(6000) }, lines = 3)
            if (application.status != ApplicationStatus.APPROVED) MainButton("Одобрить заявку", { decision = ApplicationStatus.APPROVED })
            SecondaryButton("Запросить сведения") { decision = ApplicationStatus.MORE_INFORMATION }
            SecondaryButton("Отклонить заявку") { decision = ApplicationStatus.REJECTED }
            if (application.status == ApplicationStatus.APPROVED) {
                Panel {
                    Text("Регистрационный код", style = MaterialTheme.typography.titleLarge)
                    application.codeExpires?.let { Text("Срок действия до ${DateFormats.time(it)}") }
                    code?.let { issued ->
                        SelectionContainer { Text(issued) }
                        SecondaryButton("Скопировать код") { copyPrivateText(context, "Регистрационный код", issued) }
                    }
                    Text("Передайте код заявителю по проверенному каналу связи.")
                    SecondaryButton(if (application.codeExpires == null) "Выдать код" else "Заменить код") {
                        action.run({ store.issueSpecialistCode(application.id) }, { code = it; error = null; reload() }, { error = errorText(it) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SpecialistAccountsPanel(store: Store, back: () -> Unit) {
    val action = rememberStoreAction("Обновляем доступ…")
    var revision by remember { mutableIntStateOf(0) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<SpecialistAccount?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var lookup by rememberSaveable { mutableStateOf<String?>(null) }
    val accounts = remember(store, revision, lookup, store.snapshotRevision()) {
        val login = lookup
        runCatching { if (login == null) store.specialistAccounts() else listOfNotNull(store.specialistByLogin(login)) }
            .getOrDefault(emptyList())
    }
    selected?.let { account ->
        val enable = account.status != SpecialistStatus.ACTIVE
        val actionLabel = if (enable) "Открыть доступ" else "Приостановить доступ"
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(actionLabel) },
            text = { Text(if (enable) "Подтвердите, что квалификация и личность специалиста проверены."
                else "Специалист потеряет доступ. Его аккаунт и ранее созданные программы сохранятся.") },
            confirmButton = {
                TextButton(onClick = {
                    selected = null
                    action.run({ store.setSpecialistStatus(account.key, if (enable) SpecialistStatus.ACTIVE else SpecialistStatus.SUSPENDED) }, { revision++; error = null }, { error = errorText(it) })
                }) { Text(actionLabel) }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Отмена") } }
        )
    }
    Page("Аккаунты специалистов") {
        SecondaryButton("В панель администратора", back)
        Field("Логин специалиста", query, { query = it.take(64) })
        if (query.isNotBlank()) SecondaryButton("Найти аккаунт") {
            runCatching { store.specialistByLogin(query) }
                .onSuccess { lookup = query.trim(); error = null }.onFailure { error = errorText(it) }
        }
        if (lookup != null) SecondaryButton("Показать все аккаунты") { lookup = null; query = ""; error = null }
        ErrorLine(error)
        if (accounts.isEmpty()) Text("Аккаунтов пока нет.")
        for (account in accounts) Panel {
            Text(account.name, style = MaterialTheme.typography.titleLarge)
            Text(account.login?.let { "Логин: $it" } ?: "Ранее зарегистрированный аккаунт · ${account.key.take(8)}")
            Text(account.status.label)
            SecondaryButton(if (account.status == SpecialistStatus.ACTIVE) "Приостановить доступ" else "Открыть доступ") { selected = account }
        }
    }
}

@Composable
private fun CategoriesPanel(store: Store, back: () -> Unit) {
    val action = rememberStoreAction()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val categories = remember(store, revision, store.snapshotRevision()) { runCatching { store.libraryCategories() }.getOrDefault(emptyList()) }
    remove?.let { category ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("Удалить категорию?") },
            text = { Text(category) },
            confirmButton = {
                TextButton(onClick = {
                    remove = null
                    action.run({ store.deleteLibraryCategory(category) }, { revision++; error = null }, { error = errorText(it) })
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Отмена") } }
        )
    }
    Page("Категории библиотеки") {
        SecondaryButton("В панель администратора", back)
        Field(if (editing == null) "Новая категория" else "Новое название", name, { name = it.take(100) })
        ErrorLine(error)
        MainButton(if (editing == null) "Добавить категорию" else "Сохранить название", {
            action.run({ store.saveLibraryCategory(editing, name) }, { editing = null; name = ""; revision++; error = null }, { error = errorText(it) })
        }, enabled = name.isNotBlank())
        if (editing != null) SecondaryButton("Отменить переименование") { editing = null; name = ""; error = null }
        for (category in categories) Panel {
            Text(category, style = MaterialTheme.typography.titleMedium)
            SecondaryButton("Переименовать") { editing = category; name = category; error = null }
            SecondaryButton("Удалить категорию") { remove = category }
        }
    }
}
