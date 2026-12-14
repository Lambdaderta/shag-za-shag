package ru.shagzashagom

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import java.io.File

private fun Role.signInLabel() = when (this) {
    Role.PATIENT -> "Вход пациента"
    Role.SPECIALIST -> "Вход специалиста"
    Role.REPRESENTATIVE -> "Вход представителя"
    Role.ADMIN -> "Вход администратора"
}

@Composable
internal fun LoginScreen(store: Store, onLogin: () -> Unit, onDemo: () -> Unit) {
    var role by rememberSaveable { mutableStateOf<Role?>(null) }
    var screen by rememberSaveable { mutableStateOf("login") }
    var revisionReceipt by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    val target = role
    fun back() {
        if (screen == "login") role = null else screen = "login"
        revisionReceipt = null
    }
    BackHandler(target != null) { if (!busy) back() }
    if (showAppearance) {
        BackHandler { showAppearance = false }
        Page("Настройки") {
            SecondaryButton("Назад") { showAppearance = false }
            AppearancePanel()
        }
        return
    }
    if (target == null) {
        EntryCover(isDemo = store.isDemo, online = store.isOnline, choose = { role = it }, onDemo = onDemo, onAppearance = { showAppearance = true })
        return
    }
    when (screen) {
        "application" -> ApplicationForm(store, revisionReceipt, { busy = it }, ::back)
        "track" -> ApplicationTracking(store, ::back) { receipt ->
            revisionReceipt = receipt
            screen = "application"
        }
        else -> key(target, screen) {
            CredentialsPage(store, target, screen, busy, { busy = it }, onLogin, ::back) { next -> screen = next }
        }
    }
}

@Composable
private fun EntryCover(isDemo: Boolean, online: Boolean, choose: (Role) -> Unit, onDemo: () -> Unit, onAppearance: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                AppLogo(Modifier.size(60.dp))
                TextButton(onClick = onAppearance) { Text("Оформление") }
            }
            Spacer(Modifier.height(20.dp))
            Text(if (isDemo) "Аккаунты демоверсии" else "Шаг за шагом", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground)
            Text(if (isDemo) "Вход и регистрация в учебном дневнике" else "Дневник занятий с эрготерапевтом", Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            if (!online) MainButton(if (isDemo) "К выбору роли" else "Посмотреть демоверсию", onDemo)
            Spacer(Modifier.height(28.dp))
            Text("Мой аккаунт", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(6.dp))
            JournalLink("Войти как пациент", "Упражнения, расписание и мой прогресс") { choose(Role.PATIENT) }
            JournalLink("Войти как специалист", "Пациенты, назначения и отчёты") { choose(Role.SPECIALIST) }
            JournalLink("Я представитель пациента", "Дневник пациента и связь со специалистом") { choose(Role.REPRESENTATIVE) }
            HorizontalDivider()
            TextButton(onClick = { choose(Role.ADMIN) }) { Text("Вход администратора") }
            if (online) {
                Spacer(Modifier.height(20.dp))
                JournalLink("Посмотреть демоверсию", "Учебные аккаунты на этом устройстве. Работают без интернета.", onDemo)
            }
        }
    }
}

@Composable
private fun CredentialsPage(
    store: Store, role: Role, screen: String, busy: Boolean, onBusy: (Boolean) -> Unit,
    onLogin: () -> Unit, back: () -> Unit, next: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var revealPassword by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val action = rememberStoreAction("Проверяем данные аккаунта…")
    val needsName = screen == "register" || screen == "owner"
    val codeLabel = when {
        screen == "owner" -> "Одноразовый код владельца"
        screen == "activate" -> "Регистрационный код"
        screen == "register" && role == Role.REPRESENTATIVE -> "Код приглашения пациента"
        else -> null
    }
    val title = when (screen) {
        "register" -> "Создать аккаунт"
        "activate" -> "Регистрация специалиста"
        "owner" -> "Настройка администратора"
        else -> role.signInLabel()
    }
    Page(title) {
        if (!busy) TextButton(onClick = back) { Text("Назад") }
        if (role == Role.REPRESENTATIVE && needsName) Text("Попросите пациента создать одноразовый код в настройках.")
        if (screen == "activate") Text("Укажите логин из заявки. Если аккаунт уже был создан, используйте действующий пароль.")
        if (needsName) Field("Фамилия, имя и отчество", name, { name = it.take(120) })
        Field("Логин", username, { username = it.take(64) }, keyboard = KeyboardType.Ascii)
        OutlinedTextField(
            value = password, onValueChange = { password = it.take(128) }, label = { Text("Пароль") },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                TextButton(onClick = { revealPassword = !revealPassword }) {
                    Text(if (revealPassword) "Скрыть" else "Показать")
                }
            }
        )
        if (codeLabel != null) Field(codeLabel, code, { code = it.take(128) }, keyboard = KeyboardType.Ascii)
        ErrorLine(error)
        val button = when {
            busy -> "Подождите…"
            screen == "owner" -> "Создать администратора"
            screen == "register" -> "Зарегистрироваться"
            screen == "activate" -> "Подтвердить код"
            else -> "Войти"
        }
        MainButton(button, {
            error = null
            onBusy(true)
            val login = username
            val secret = password
            val fullName = name
            val token = code
            action.run({
                when (screen) {
                    "register" -> store.register(login, secret, fullName, role, token)
                    "activate" -> store.redeemSpecialistCode(login, secret, token)
                    "owner" -> store.setUpAdmin(login, secret, fullName, token)
                    else -> store.login(login, secret, role)
                }
            }, { onBusy(false); password = ""; code = ""; onLogin() }, { onBusy(false); error = errorText(it) })
        }, enabled = !busy && username.isNotBlank() && password.isNotEmpty() &&
            (!needsName || name.isNotBlank()) && (codeLabel == null || code.isNotBlank()))
        if (screen == "login" && !busy) when (role) {
            Role.PATIENT, Role.REPRESENTATIVE -> SecondaryButton("Создать аккаунт") { next("register") }
            Role.SPECIALIST -> {
                Column {
                    JournalLink("Подать заявку", "Приложите документ об образовании") { next("application") }
                    JournalLink("Проверить статус заявки") { next("track") }
                    JournalLink("Активировать аккаунт", "Если администратор уже выдал код") { next("activate") }
                }
            }
            Role.ADMIN -> if (remember(store, store.snapshotRevision()) { store.canSetUpAdmin() }) {
                SecondaryButton("Настроить первого администратора") { next("owner") }
            }
        }
    }
}

@Composable
private fun ApplicationForm(store: Store, revisionReceipt: String?, onBusy: (Boolean) -> Unit, back: () -> Unit) {
    val action = rememberStoreAction("Отправляем заявку…")
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var login by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    var specialty by rememberSaveable { mutableStateOf("") }
    var education by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var document by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var receipt by rememberSaveable { mutableStateOf<String?>(null) }
    fun cancel() {
        if (!busy) {
            document?.let { File(File(context.filesDir, "credential_docs"), it).delete() }
            back()
        }
    }
    BackHandler { cancel() }
    Page(if (revisionReceipt == null) "Заявка специалиста" else "Дополнить заявку") {
        SecondaryButton("Назад", ::cancel)
        val saved = receipt
        if (saved != null) {
            Panel {
                Text("Заявка на рассмотрении. Сохраните номер для проверки статуса.")
                androidx.compose.foundation.text.selection.SelectionContainer { Text(saved) }
                SecondaryButton("Скопировать номер") { copyPrivateText(context, "Номер заявки", saved) }
            }
        } else {
            Text(if (store.isOnline) "Администратор получит заявку и проверит документ об образовании."
                else "Заявка останется на этом устройстве. Её можно проверить в кабинете администратора.")
            if (revisionReceipt != null) Text("Укажите прежний логин. Можно оставить ранее приложенный документ.")
            Field("Фамилия, имя и отчество", name, { name = it.take(120) })
            Field("Логин для регистрации", login, { login = it.take(64) }, keyboard = KeyboardType.Ascii)
            Field("Телефон или электронная почта", contact, { contact = it.take(300) })
            Field("Специальность", specialty, { specialty = it.take(200) })
            Field("Образование", education, { education = it.take(3000) }, lines = 2)
            Field("Дополнительные сведения", notes, { notes = it.take(6000) }, lines = 2)
            CredentialField(document, { document = it }, { busy = it; onBusy(it) })
            ErrorLine(error)
            MainButton("Подать заявку", {
                action.run({ store.submitApplication(name, login, contact, specialty, education, notes, document, revisionReceipt) }, { receipt = it; document = null; error = null }, { error = errorText(it) })
            }, enabled = !busy && name.isNotBlank() && login.isNotBlank() && contact.isNotBlank() &&
                specialty.isNotBlank() && education.isNotBlank() && (document != null || revisionReceipt != null))
        }
    }
}

@Composable
private fun ApplicationTracking(store: Store, back: () -> Unit, amend: (String) -> Unit) {
    val action = rememberStoreAction("Проверяем статус…")
    var receipt by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<ApplicationProgress?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Page("Статус заявки") {
        SecondaryButton("Назад", back)
        Field("Номер заявки", receipt, { receipt = it.take(64); result = null; error = null }, keyboard = KeyboardType.Ascii)
        MainButton("Проверить", {
            action.run({ store.applicationProgress(receipt) }, { result = it; error = null }, { result = null; error = errorText(it) })
        }, enabled = receipt.isNotBlank())
        ErrorLine(error)
        result?.let { progress ->
            Panel {
                Text(progress.status.label, style = MaterialTheme.typography.titleMedium)
                if (progress.feedback.isNotBlank()) Text(progress.feedback)
                if (progress.activated) Text("Аккаунт активирован.")
                if (progress.status == ApplicationStatus.MORE_INFORMATION) SecondaryButton("Дополнить заявку") { amend(receipt.trim()) }
                if (progress.status == ApplicationStatus.APPROVED && !progress.activated) Text("Регистрационный код передаёт администратор.")
            }
        }
    }
}
