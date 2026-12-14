package ru.shagzashagom

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun DemoWorkspace(model: MainModel, leave: () -> Unit) {
    var chooseRole by rememberSaveable { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    val result by produceState<Result<Store>?>(null, model, attempt) {
        value = null
        value = runCatching { model.demoStore() }
    }
    val store = result?.getOrNull()
    BackHandler(onBack = { if (chooseRole) leave() else chooseRole = true })
    when {
        !chooseRole && store != null ->
            App(store, onDemo = { chooseRole = true })
        else -> {
            val action = rememberStoreAction("Открываем учебный кабинет…")
            var selectionError by remember { mutableStateOf<String?>(null) }
            fun open(role: Role) {
                if (store == null) return
                action.run({ store.selectDemoRole(role) }, { chooseRole = false }, { selectionError = errorText(it) })
            }
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = leave, contentPadding = PaddingValues(horizontal = 0.dp)) {
                        Icon(painterResource(R.drawable.ic_nav_back), null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Ко входу")
                    }
                    Text("Демоверсия", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    Text("Здесь вымышленные пациенты. Сохраните отчёт за Анну, затем откройте его в кабинете специалиста.",
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (store != null) {
                        ErrorLine(selectionError)
                        MainButton("Кабинет пациента", { open(Role.PATIENT) })
                        SecondaryButton("Кабинет специалиста") { open(Role.SPECIALIST) }
                        JournalLink("Кабинет представителя", "Помощь Анне и переписка со специалистом") { open(Role.REPRESENTATIVE) }
                        JournalLink("Кабинет администратора", "Библиотека и допуск специалистов") { open(Role.ADMIN) }
                        JournalLink("Вход и регистрация", "Проверить приглашение или код из учебной заявки") {
                            action.run(store::logout, { chooseRole = false }, { selectionError = errorText(it) })
                        }
                    } else if (result?.isFailure == true) {
                        ErrorLine("Не удалось открыть демоверсию на этом устройстве.")
                        SecondaryButton("Попробовать снова") { attempt++ }
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Открываем учебный дневник…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
