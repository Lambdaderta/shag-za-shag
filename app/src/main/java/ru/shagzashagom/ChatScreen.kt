package ru.shagzashagom

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal fun chatAuthor(role: Role, ownRole: Role, contactName: String): String = when {
    role == ownRole -> "Вы"
    ownRole == Role.SPECIALIST || role == Role.SPECIALIST -> contactName
    role == Role.REPRESENTATIVE -> "Представитель"
    else -> "Пациент"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(store: Store, conversation: Conversation, onBack: () -> Unit, onSettings: (() -> Unit)? = null) {
    val action = rememberStoreAction("Отправляем сообщение…")
    val snapshot = store.snapshotRevision()
    val connection by store.connectionState.collectAsState()
    val ownRole = remember(store, conversation, snapshot) { store.role }
    val contact = remember(store, conversation, snapshot) { runCatching { store.chatParticipantName(conversation) } }
    val name = contact.getOrNull()
    var draft by rememberSaveable(conversation.patientId, conversation.representative) { mutableStateOf("") }
    var replyId by rememberSaveable(conversation.patientId, conversation.representative) { mutableStateOf<String?>(null) }
    var revision by remember(conversation) { mutableIntStateOf(0) }
    var operationError by remember(conversation) { mutableStateOf<String?>(null) }
    var menu by remember(conversation) { mutableStateOf<ChatMessage?>(null) }
    var forwarding by remember(conversation) { mutableStateOf<ChatMessage?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val scroll = rememberLazyListState()
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val history = remember(store, conversation, name, revision, snapshot) {
        runCatching { if (name == null) emptyList() else store.messages(conversation).sortedBy { it.createdAt }.asReversed() }
    }
    val messages = history.getOrDefault(emptyList())
    // Remember the position before LazyColumn anchors the old first key after an incoming message.
    val newest = messages.firstOrNull()?.id
    val followLatest = remember(conversation, newest) {
        scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0
    }
    LaunchedEffect(conversation, newest) {
        if (newest != null && followLatest) scroll.requestScrollToItem(0)
    }
    val byId = remember(messages) { messages.associateBy { it.id } }
    val replying = byId[replyId]
    val failure = (contact.exceptionOrNull() ?: history.exceptionOrNull())?.let(::errorText)
    val unread = messages.filter { it.readAt == null && (it.role == Role.SPECIALIST) != (ownRole == Role.SPECIALIST) }.map { it.id }
    var markingRead by remember(conversation) { mutableStateOf(false) }
    LaunchedEffect(store, conversation, unread, connection) {
        if (name != null && unread.isNotEmpty() && connection == null) {
            markingRead = true
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { store.readMessages(conversation) } }
                    .onSuccess { revision++ }.onFailure { operationError = errorText(it) }
            } finally { markingRead = false }
        }
    }

    fun reply(entry: ChatMessage) {
        replyId = entry.id
        menu = null
        scope.launch {
            withFrameNanos { }
            inputFocus.requestFocus()
            keyboard?.show()
        }
    }

    fun send() {
        if (draft.isBlank() || action.busy) return
        val body = draft
        val quoted = replyId
        action.run({ store.send(conversation, body, quoted) }, {
            draft = ""
            replyId = null
            operationError = null
            revision++
            scroll.requestScrollToItem(0)
        }, { operationError = errorText(it) })
    }

    menu?.let { entry ->
        ModalBottomSheet(onDismissRequest = { menu = null }) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
                Text(entry.body, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
                HorizontalDivider()
                ChatAction("Ответить") { reply(entry) }
                ChatAction("Скопировать") {
                    menu = null
                    runCatching { copyPrivateText(context, "Сообщение", entry.body) }
                        .onSuccess { scope.launch { snackbar.showSnackbar("Сообщение скопировано") } }
                        .onFailure { operationError = errorText(it) }
                }
                ChatAction("Переслать") { menu = null; forwarding = entry }
            }
        }
    }
    forwarding?.let { entry ->
        val available = remember(store, conversation, snapshot) { runCatching { store.chatContacts(conversation.patientId) } }
        ModalBottomSheet(onDismissRequest = { forwarding = null }) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
                Text("Переслать в чат", style = MaterialTheme.typography.titleLarge)
                available.exceptionOrNull()?.let { ErrorLine(errorText(it)) }
                val contacts = available.getOrNull().orEmpty()
                if (available.isSuccess && contacts.isEmpty()) Text("Доступных чатов нет.")
                for (target in contacts) {
                    val suffix = when {
                        target.conversation == conversation -> " · текущий чат"
                        target.conversation.representative != null -> " · представитель"
                        else -> " · пациент"
                    }
                    ChatAction(target.name + suffix) {
                        forwarding = null
                        action.run({ store.forward(conversation, entry.id, target.conversation) }, {
                            operationError = null
                            if (target.conversation == conversation) {
                                revision++
                                scroll.requestScrollToItem(0)
                            }
                            scope.launch { snackbar.showSnackbar("Сообщение переслано") }
                        }, { operationError = errorText(it) })
                    }
                }
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surfaceContainerLow), horizontalAlignment = Alignment.CenterHorizontally) {
        ChatHeader(name, ownRole, conversation.representative != null, onBack)
        val chatWidth = Modifier.widthIn(max = 740.dp).fillMaxWidth()
        if (name == null || failure != null || ownRole == null) {
            Box(Modifier.weight(1f).then(chatWidth).padding(20.dp), contentAlignment = Alignment.Center) {
                Panel {
                    Text(failure ?: "Для переписки выберите специалиста в настройках пациента.")
                    if (failure == null && onSettings != null) SecondaryButton("Открыть настройки", onSettings)
                }
            }
        } else {
            Box(Modifier.weight(1f).then(chatWidth)) {
                ChatTimeline(messages, byId, ownRole, name, scroll, Modifier.fillMaxSize(),
                    onMenu = { menu = it }, onReply = ::reply, onJump = { id ->
                        val index = messages.indexOfFirst { it.id == id }
                        if (index >= 0) scope.launch { scroll.animateScrollToItem(index) }
                    })
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
            Surface(Modifier.fillMaxWidth(), color = colors.surface) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HorizontalDivider()
                    Column(chatWidth.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        if (markingRead) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        ErrorLine(operationError)
                        if (replying != null) {
                            Row(Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                ChatReplyIcon(Modifier.size(20.dp), tint = colors.primary)
                                Column(Modifier.weight(1f)) {
                                    Text(chatAuthor(replying.role, ownRole, name), style = MaterialTheme.typography.labelLarge,
                                        color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(replying.body, style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { replyId = null }) {
                                    Icon(painterResource(R.drawable.ic_chat_close), "Отменить ответ")
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            OutlinedTextField(
                                value = draft, onValueChange = { draft = it.take(3000) },
                                modifier = Modifier.weight(1f).focusRequester(inputFocus),
                                placeholder = { Text("Сообщение") }, minLines = 1, maxLines = 4,
                                shape = RoundedCornerShape(16.dp),
                                textStyle = MaterialTheme.typography.bodyLarge,
                                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = colors.outlineVariant),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                            )
                            ChatSendButton(draft.isNotBlank() && !action.busy, ::send)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatSendButton(enabled: Boolean, send: () -> Unit) {
    val currentSend by rememberUpdatedState(send)
    val haptic = LocalHapticFeedback.current
    val threshold = with(LocalDensity.current) { 32.dp.toPx() }
    var lift by remember(enabled) { mutableFloatStateOf(0f) }
    val armed = lift >= threshold
    FilledIconButton(
        onClick = send, enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = IconButtonDefaults.filledIconButtonColors(containerColor =
            if (armed) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary),
        modifier = Modifier.size(56.dp).pointerInput(enabled, threshold) {
            if (!enabled) return@pointerInput
            var travel = 0f
            var firstMove = true
            try {
                detectVerticalDragGestures(
                    onDragStart = { travel = 0f; firstMove = true },
                    onDragCancel = { lift = 0f },
                    onDragEnd = {
                        val shouldSend = lift >= threshold
                        lift = 0f
                        if (shouldSend) currentSend()
                    },
                    onVerticalDrag = { _, delta ->
                        // The detector reports movement beyond touch slop on the first drag event.
                        if (firstMove && delta != 0f) {
                            travel = if (delta < 0f) viewConfiguration.touchSlop else -viewConfiguration.touchSlop
                            firstMove = false
                        }
                        travel -= delta
                        if (lift < threshold && travel >= threshold) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        lift = travel.coerceIn(0f, threshold * 1.3f)
                    }
                )
            } finally {
                lift = 0f
            }
        }
    ) {
        Icon(painterResource(R.drawable.ic_chat_send), "Отправить сообщение",
            modifier = Modifier.graphicsLayer { translationY = -lift * 0.16f })
    }
}

@Composable
private fun ChatAction(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)) {
        Text(label, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ChatHeader(name: String?, role: Role?, representativeChat: Boolean, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = colors.surface) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.widthIn(max = 740.dp).fillMaxWidth().heightIn(min = 66.dp)
                .padding(start = 2.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_chat_back), "Назад") }
                if (name != null) {
                    val initials = name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
                    Box(Modifier.size(40.dp).background(colors.secondaryContainer, RoundedCornerShape(12.dp))
                        .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                        Text(initials, style = MaterialTheme.typography.titleMedium, color = colors.onSecondaryContainer)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(name ?: "Чат со специалистом", Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(when {
                        name == null -> "Личная переписка"
                        role == Role.SPECIALIST && representativeChat -> "Представитель пациента"
                        role == Role.SPECIALIST -> "Пациент"
                        else -> "Специалист"
                    }, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
            HorizontalDivider()
        }
    }
}
