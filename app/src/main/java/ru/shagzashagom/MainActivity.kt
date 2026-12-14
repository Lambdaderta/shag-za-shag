package ru.shagzashagom

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ShagTheme(this) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val model: MainModel = viewModel()
                    val store by model.store.collectAsStateWithLifecycle()
                    val error by model.failure.collectAsStateWithLifecycle()
                    var demo by rememberSaveable { mutableStateOf(false) }
                    val online = store as? OnlineStore
                    LaunchedEffect(online, demo) {
                        if (online == null || demo) return@LaunchedEffect
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            withContext(Dispatchers.IO) {
                                while (isActive) {
                                    if (online.role != null) {
                                        try {
                                            online.refresh()
                                        } catch (_: java.io.IOException) {
                                            // Keep the last authorized view until the next successful request.
                                        } catch (_: OnlineApiException) {
                                            online.connectionState.value = "Не удалось обновить данные. Попробуем ещё раз."
                                        }
                                    }
                                    delay(3000)
                                }
                            }
                        }
                    }
                    when {
                        demo -> DemoWorkspace(model) { demo = false }
                        error && onlineConfigured(this@MainActivity) -> Page("Нет связи с сервером") {
                            Text("Проверьте подключение к интернету. В демоверсии можно открыть учебные записи без сети.")
                            MainButton("Повторить", model::open)
                            TextButton(onClick = { demo = true }) { Text("Посмотреть демоверсию") }
                        }
                        error -> Page("Хранилище недоступно") {
                            Text("Проверьте доступное место на устройстве и попробуйте снова. Сохранённые записи не сбрасываются.")
                            MainButton("Повторить", model::open)
                        }
                        store == null -> Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        else -> App(store!!, onDemo = { demo = true })
                    }
                }
            }
        }
    }
}

class MainModel(app: android.app.Application) : AndroidViewModel(app) {
    private val loaded = MutableStateFlow<Store?>(null)
    private val failed = MutableStateFlow(false)
    val store = loaded.asStateFlow()
    val failure = failed.asStateFlow()

    private val demo = lazy { Store(app, Clock.systemDefaultZone(), demoDatabaseName) }
    internal suspend fun demoStore(): Store = withContext(Dispatchers.IO) { demo.value }

    init { open() }

    override fun onCleared() {
        loaded.value?.close()
        if (demo.isInitialized()) demo.value.close()
        super.onCleared()
    }

    fun open() {
        viewModelScope.launch {
            failed.value = false
            val result = withContext(Dispatchers.IO) { runCatching { openStore(getApplication()) } }
            loaded.value = result.getOrNull()
            failed.value = result.isFailure
        }
    }
}

internal fun errorText(error: Throwable): String =
    when (error) {
        is java.io.IOException -> "Не удалось связаться с сервером. Проверьте интернет и повторите попытку."
        is IllegalArgumentException, is SecurityException, is IllegalStateException ->
            error.message?.takeIf { it.any { ch -> ch in 'А'..'я' } }
                ?: "Действие недоступно. Проверьте данные и повторите попытку."
        else -> "Не удалось сохранить изменения. Повторите попытку."
    }

internal class StoreAction(private val scope: kotlinx.coroutines.CoroutineScope) {
    var busy by mutableStateOf(false)
        private set

    fun <T> run(work: () -> T, success: (T) -> Unit, failure: (Throwable) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { runCatching(work) }
                result.fold(success, failure)
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberStoreAction(label: String = "Сохраняем изменения…"): StoreAction {
    val scope = rememberCoroutineScope()
    val action = remember(scope) { StoreAction(scope) }
    if (action.busy) AlertDialog(
        onDismissRequest = {},
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {},
        properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    )
    return action
}

@Composable
internal fun Store.snapshotRevision(): Int = treatmentChanges.collectAsStateWithLifecycle().value

@Composable
internal fun MainButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        Text(label)
    }
}

@Composable
internal fun SecondaryButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(label) }
}

@Composable
internal fun Page(
    title: String,
    description: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 660.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(title, Modifier.semantics { heading() }, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineMedium)
            if (description != null) Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
    }
}

@Composable
internal fun ErrorLine(text: String?) {
    if (text.isNullOrBlank()) return
    Surface(
        color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Text(text, Modifier.fillMaxWidth().padding(12.dp))
    }
}

@Composable
internal fun Field(
    label: String, value: String, change: (String) -> Unit, lines: Int = 1,
    keyboard: KeyboardType = KeyboardType.Text, placeholder: String? = null
) {
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = lines == 1, minLines = lines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        placeholder = placeholder?.let { sample -> { Text(sample) } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun App(store: Store, onDemo: () -> Unit) {
    val connection by store.connectionState.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().then(if (connection != null) Modifier.statusBarsPadding() else Modifier)) {
        connection?.let { message ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(message, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Box(Modifier.weight(1f)) { AppContent(store, onDemo) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppContent(store: Store, onDemo: () -> Unit) {
    val revision = store.snapshotRevision()
    var sessionRevision by remember { mutableIntStateOf(0) }
    // A login switches workspace only after its callback has completed.
    val signedIn = remember(store, sessionRevision) { store.role }
    val role = if (signedIn == null) null else remember(store, revision, sessionRevision) { store.role }
    val patientId = remember(store, role, revision, sessionRevision) { store.patientId }
    var route by rememberSaveable(sessionRevision) { mutableStateOf("home") }
    var beginFirstTask by rememberSaveable(sessionRevision) { mutableStateOf(false) }
    var taskKey by rememberSaveable(sessionRevision) { mutableStateOf<String?>(null) }
    var selectedPatient by rememberSaveable(sessionRevision) { mutableStateOf<String?>(null) }
    var specialistTab by rememberSaveable(sessionRevision) { mutableStateOf("card") }
    var detailFromList by rememberSaveable(sessionRevision) { mutableStateOf(false) }
    var chatRepresentative by rememberSaveable(sessionRevision) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val profile = remember(patientId, role, refresh, revision) { patientId?.let { runCatching { store.patient(it) }.getOrNull() } }
    val profileRequired = role in listOf(Role.PATIENT, Role.REPRESENTATIVE) && profile?.age == null
    val needsSurvey = remember(patientId, role, refresh, revision) {
        role in listOf(Role.PATIENT, Role.REPRESENTATIVE) && patientId != null &&
            runCatching { store.assessments(patientId).none { !it.confirmed } }.getOrDefault(false)
    }
    fun navigate(next: String) {
        beginFirstTask = next == "begin"
        taskKey = next.takeIf { it.startsWith("task:") }?.removePrefix("task:")
        route = if (beginFirstTask || taskKey != null) "today" else next
    }
    fun back() {
        if (route == "patient" && specialistTab != "card" && !detailFromList) specialistTab = "card"
        else route = "home"
    }
    fun sessionChanged() { sessionRevision++; refresh++ }

    val logoutAction = rememberStoreAction("Выходим из аккаунта…")
    var logoutFailure by remember { mutableStateOf<String?>(null) }
    fun logout() {
        logoutAction.run(store::logout, {
            selectedPatient = null
            if (store.isDemo) onDemo() else sessionChanged()
        }, { logoutFailure = errorText(it) })
    }
    logoutFailure?.let { message ->
        AlertDialog(onDismissRequest = { logoutFailure = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { logoutFailure = null }) { Text("Закрыть") } })
    }
    if (role == null) {
        LaunchedEffect(signedIn) { if (signedIn != null) sessionChanged() }
        Box(Modifier.safeDrawingPadding().imePadding()) { LoginScreen(store, ::sessionChanged, onDemo) }
        return
    }
    if (role == Role.ADMIN) {
        Box(Modifier.safeDrawingPadding().imePadding()) {
            AdminScreen(store, ::logout)
        }
        return
    }
    if (role in listOf(Role.PATIENT, Role.REPRESENTATIVE) && profile == null) {
        Page("Карточка пациента недоступна") { SecondaryButton("Выйти из аккаунта", ::logout) }
        return
    }

    BackHandler(route != "home", onBack = ::back)
    val gatedRoute = if ((profileRequired || needsSurvey) && route == "today") "home" else route
    val inChat = gatedRoute == "chat" || (gatedRoute == "patient" && specialistTab == "chat")
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (!inChat) Column {
                TopAppBar(
                    title = {
                        Text(if (store.isDemo) "Демо" else "Шаг за шагом",
                            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        if (route != "home") IconButton(onClick = { dispatcher?.onBackPressed() }) {
                            Icon(painterResource(R.drawable.ic_nav_back), "Назад")
                        } else AppLogo(Modifier.padding(start = 12.dp, end = 2.dp).size(36.dp))
                    },
                    actions = {
                        if (store.isDemo && route == "home") TextButton(onClick = onDemo) { Text("Сменить роль") }
                        if (route == "home") {
                            if (LocalDensity.current.fontScale > 1.25f) IconButton(onClick = { navigate("settings") }) {
                                Icon(painterResource(R.drawable.ic_nav_settings), "Настройки")
                            } else TextButton(onClick = { navigate("settings") }) { Text("Настройки") }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        bottomBar = {
            if (!inChat && gatedRoute in listOf("home", "today", "progress", "library") && selectedPatient == null) {
                JournalNavigation(role, gatedRoute, !profileRequired && !needsSurvey, ::navigate)
            }
        }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
            when (gatedRoute) {
                "settings" -> SettingsScreen(store, patientId, role, onLogout = ::logout, onProfile = { navigate("intake") })
                "link" -> if (patientId != null && role == Role.PATIENT) SpecialistLinkPage(store, patientId) { refresh++; navigate("home") }
                "intake" -> if (profile != null) IntakeScreen(store, profile) { refresh++; navigate("home") }
                "today" -> if (patientId != null) TodayScreen(
                    store, patientId, { navigate("progress") }, beginFirst = beginFirstTask, initialTaskKey = taskKey
                )
                "progress" -> if (patientId != null) ProgressScreen(store, patientId)
                "assessment" -> if (patientId != null) AssessmentScreen(store, patientId, role) { refresh++; navigate("home") }
                "chat" -> if (patientId != null) {
                    val conversation = remember(patientId, role, revision) { runCatching { store.ownConversation(patientId) }.getOrNull() }
                    if (conversation != null) ChatScreen(store, conversation, onBack = ::back,
                        onSettings = if (role == Role.PATIENT) ({ navigate("settings") }) else null)
                    else Page("Переписка недоступна") { SecondaryButton("На главную", ::back) }
                }
                "library" -> LibraryScreen(store)
                "patient" -> {
                    val pid = selectedPatient
                    if (pid != null && role == Role.SPECIALIST) {
                        val accessible = remember(store, pid, revision) { runCatching { store.patient(pid) }.isSuccess }
                        if (!accessible) {
                            Page("Доступ к карточке закрыт") { SecondaryButton("К списку пациентов") { navigate("home") } }
                            return@Box
                        }
                        Column(Modifier.fillMaxSize()) {
                            if (specialistTab != "card" && !inChat) {
                                TextButton(onClick = { specialistTab = "card"; detailFromList = false }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("В карточку пациента") }
                            }
                            Box(Modifier.weight(1f)) {
                                when (specialistTab) {
                                    "reports" -> TherapyScreen(store, pid, initialTab = "reports")
                                    "therapy" -> TherapyScreen(store, pid)
                                    "assessment" -> AssessmentScreen(store, pid, role) { specialistTab = "card" }
                                    "progress" -> ProgressScreen(store, pid, specialist = true)
                                    "chat" -> ChatScreen(store, Conversation(pid, chatRepresentative), onBack = ::back)
                                    else -> PatientCard(store, pid, navigate = {
                                        chatRepresentative = null
                                        specialistTab = it
                                    }, openRepresentative = { representative ->
                                        chatRepresentative = representative
                                        specialistTab = "chat"
                                    })
                                }
                            }
                        }
                    }
                }
                else -> if (role == Role.SPECIALIST) {
                    SpecialistHome(store) { id, destination ->
                        selectedPatient = id
                        specialistTab = destination
                        detailFromList = destination != "card"
                        navigate("patient")
                    }
                } else if (profile != null && patientId != null) {
                    PatientHome(store, profile, profileRequired, needsSurvey, ::navigate)
                }
            }
        }
    }
    LaunchedEffect(route) {
        if (route != "patient") selectedPatient = null
    }
}

private data class Destination(val route: String, val title: String, val icon: Int)

private val patientDestinations = listOf(
    Destination("home", "Главная", R.drawable.ic_nav_home),
    Destination("today", "Задания", R.drawable.ic_nav_tasks),
    Destination("progress", "Прогресс", R.drawable.ic_nav_progress),
    Destination("chat", "Чат", R.drawable.ic_nav_chat)
)
private val specialistDestinations = listOf(
    Destination("home", "Пациенты", R.drawable.ic_nav_people),
    Destination("library", "Библиотека", R.drawable.ic_nav_library)
)

@Composable
private fun JournalNavigation(role: Role, active: String, tasksEnabled: Boolean, navigate: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val items = if (role == Role.SPECIALIST) specialistDestinations else patientDestinations
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val shortOfWidth = maxWidth / items.size < 81.dp * LocalDensity.current.fontScale
        if (shortOfWidth) {
            Column(Modifier.fillMaxWidth().background(colors.surface)
                .windowInsetsPadding(NavigationBarDefaults.windowInsets).selectableGroup()) {
                HorizontalDivider()
                for (pair in items.chunked(2)) Row(Modifier.fillMaxWidth()) {
                    for (item in pair) {
                        val selected = item.route == active
                        val enabled = item.route != "today" || tasksEnabled
                        val ink = when {
                            selected -> colors.primary
                            enabled -> colors.onSurface
                            else -> colors.onSurface.copy(alpha = 0.38f)
                        }
                        Row(Modifier.weight(1f).background(if (selected) colors.primaryContainer else colors.surface)
                            .selectable(selected, enabled = enabled, role = SemanticRole.Tab) { navigate(item.route) }
                            .heightIn(min = 50.dp).padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Icon(painterResource(item.icon), null, Modifier.size(20.dp), tint = ink)
                            Text(item.title, color = ink, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        } else NavigationBar(containerColor = colors.surface) {
            for (item in items) NavigationBarItem(
                selected = active == item.route, onClick = { navigate(item.route) },
                enabled = item.route != "today" || tasksEnabled,
                icon = { Icon(painterResource(item.icon), null) }, label = { Text(item.title) }
            )
        }
    }
}

@Composable
private fun IntakeScreen(store: Store, patient: Patient, saved: () -> Unit) {
    val action = rememberStoreAction("Сохраняем анкету…")
    var name by rememberSaveable(patient.id) { mutableStateOf(patient.name) }
    var age by rememberSaveable(patient.id) { mutableStateOf(patient.age?.toString().orEmpty()) }
    var diagnosis by rememberSaveable(patient.id) { mutableStateOf(patient.diagnosis) }
    val eventDate = key(patient.id) { rememberTextFieldState(eventDateDigits(patient.eventDate).orEmpty()) }
    val dateDigits = eventDate.text.toString()
    val parsedDate = remember(dateDigits) { parseEventDate(dateDigits) }
    val dateFocus = remember { FocusRequester() }
    var checkDate by rememberSaveable(patient.id) { mutableStateOf(false) }
    var contraindications by rememberSaveable(patient.id) { mutableStateOf(patient.contraindications) }
    var info by rememberSaveable(patient.id) { mutableStateOf(patient.info) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Page("Анкета пациента", "Медицинские сведения доступны вам, вашему представителю и закреплённому специалисту.") {
        Field("Фамилия, имя и отчество", name, { name = it.take(120) })
        Field("Возраст на дату заполнения", age, { age = it.take(3) }, keyboard = KeyboardType.Number)
        Field("Диагноз со слов пациента", diagnosis, { diagnosis = it.take(1800) }, lines = 2)
        EventDateField(
            eventDate, if (checkDate) eventDateError(dateDigits, parsedDate, LocalDate.now()) else null,
            Modifier.fillMaxWidth().focusRequester(dateFocus)
        )
        Field("Противопоказания", contraindications, { contraindications = it.take(1800) }, lines = 2, placeholder = "Укажите известные ограничения")
        Field("Дополнительная информация", info, { info = it.take(1800) }, lines = 2)
        ErrorLine(error)
        MainButton("Сохранить анкету", onClick = {
            error = null
            val parsedAge = age.toIntOrNull()
            val digits = eventDate.text.toString()
            val date = parseEventDate(digits)
            when {
                name.trim().length < 2 -> error = "Укажите имя пациента."
                parsedAge == null || parsedAge !in 0..125 -> error = "Укажите возраст от 0 до 125 лет."
                eventDateError(digits, date, LocalDate.now()) != null -> {
                    checkDate = true
                    dateFocus.requestFocus()
                }
                else -> action.run({
                    store.savePatient(patient.copy(
                        name = name.trim(), age = parsedAge, diagnosis = diagnosis.trim(),
                        eventDate = date?.toString().orEmpty(), contraindications = contraindications.trim(), info = info.trim()
                    ))
                }, { saved() }, { error = errorText(it) })
            }
        })
    }
}

internal object DateFormats {
    private val locale = java.util.Locale.forLanguageTag("ru-RU")
    val full: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("d MMMM, EEEE", locale)
    val short: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy", locale)
    val timestamp: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", locale)
    fun time(millis: Long): String = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).format(timestamp)
}
