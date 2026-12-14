package ru.shagzashagom

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

private val messageTime = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun ChatTimeline(
    messages: List<ChatMessage>,
    byId: Map<String, ChatMessage>,
    ownRole: Role,
    contactName: String,
    scroll: LazyListState,
    modifier: Modifier,
    onMenu: (ChatMessage) -> Unit,
    onReply: (ChatMessage) -> Unit,
    onJump: (String) -> Unit,
) {
    BoxWithConstraints(modifier) {
        if (messages.isEmpty()) {
            Text("Сообщений пока нет.", Modifier.align(Alignment.Center).padding(18.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            return@BoxWithConstraints
        }
        val today = currentProgressDate()
        val zone = ZoneId.systemDefault()
        val bubbleWidth = minOf(540.dp, (maxWidth - 28.dp) * 0.92f)
        LazyColumn(
            state = scroll, reverseLayout = true, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.Bottom),
        ) {
            items(messages.size, key = { messages[it].id }) { index ->
                val entry = messages[index]
                val sent = Instant.ofEpochMilli(entry.createdAt).atZone(zone)
                val previous = messages.getOrNull(index + 1)
                val day = sent.toLocalDate()
                val newDay = previous == null || Instant.ofEpochMilli(previous.createdAt).atZone(zone).toLocalDate() != day
                val newGroup = newDay || previous?.role != entry.role
                val outgoing = entry.role == ownRole
                Column(Modifier.fillMaxWidth()) {
                    if (newDay) {
                        val label = when (day) {
                            today -> "Сегодня"
                            today.minusDays(1) -> "Вчера"
                            else -> day.format(DateFormats.short)
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            HorizontalDivider(Modifier.weight(1f))
                            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                            HorizontalDivider(Modifier.weight(1f))
                        }
                    }
                    val quoted = byId[entry.replyTo]
                    MessageBubble(
                        entry = entry, time = sent.format(messageTime), outgoing = outgoing,
                        author = if (!outgoing && newGroup) chatAuthor(entry.role, ownRole, contactName) else null,
                        width = bubbleWidth, quoted = quoted,
                        quotedAuthor = quoted?.let { chatAuthor(it.role, ownRole, contactName) },
                        modifier = Modifier.align(if (outgoing) Alignment.End else Alignment.Start)
                            .padding(top = if (newGroup && !newDay) 8.dp else 0.dp),
                        onMenu = { onMenu(entry) }, onReply = { onReply(entry) }, onJump = onJump,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageBubble(
    entry: ChatMessage, time: String, outgoing: Boolean, author: String?, width: Dp,
    quoted: ChatMessage?, quotedAuthor: String?, modifier: Modifier,
    onMenu: () -> Unit, onReply: () -> Unit, onJump: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val shape = RoundedCornerShape(
        topStart = 16.dp, topEnd = 16.dp, bottomStart = if (outgoing) 16.dp else 4.dp,
        bottomEnd = if (outgoing) 4.dp else 16.dp,
    )
    val currentMenu by rememberUpdatedState(onMenu)
    val currentReply by rememberUpdatedState(onReply)
    val threshold = with(LocalDensity.current) { 30.dp.toPx() }
    val haptic = LocalHapticFeedback.current
    var distance by remember(entry.id) { mutableFloatStateOf(0f) }
    var dragging by remember(entry.id) { mutableStateOf(false) }
    val offset by animateFloatAsState(
        targetValue = distance, animationSpec = if (dragging) snap() else tween(135), label = "reply swipe",
    )
    Box(modifier.widthIn(max = width).testTag("chat-message-" + entry.id)
        .semantics { onLongClick(label = "Действия с сообщением") { currentMenu(); true } }
        .pointerInput(entry.id, threshold, haptic) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val slop = viewConfiguration.touchSlop
                var direction = 0f
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.singleOrNull() ?: break
                        if (change.id != down.id || change.isConsumed) break
                        val delta = change.position.x - down.position.x
                        val horizontal = abs(delta)
                        val vertical = abs(change.position.y - down.position.y)
                        if (!change.pressed) {
                            val travel = direction * delta
                            if (dragging && travel >= threshold && travel > vertical) currentReply()
                            break
                        }
                        if (!dragging) {
                            if (vertical > slop && horizontal <= vertical * 1.4f) break
                            if (horizontal <= slop || horizontal <= vertical * 1.4f) continue
                            direction = if (delta < 0f) -1f else 1f
                            dragging = true
                        }
                        val travel = direction * delta
                        if (travel < -slop || vertical > maxOf(slop, travel)) break
                        val next = travel.coerceIn(0f, threshold * 1.5f)
                        if (abs(distance) < threshold && next >= threshold) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        distance = direction * next
                        change.consume()
                    }
                } finally {
                    dragging = false
                    distance = 0f
                }
            }
        }) {
        if (abs(offset) > 1f) {
            val edge = if (offset > 0f) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight
            val ready = abs(distance) >= threshold
            Box(Modifier.align(edge).padding(horizontal = 2.dp).size(26.dp)
                .graphicsLayer { alpha = (abs(offset) / threshold).coerceIn(0f, 1f) }
                .background(if (ready) colors.primary else colors.surfaceContainerHigh, CircleShape),
                contentAlignment = Alignment.Center) {
                ChatReplyIcon(Modifier.size(15.dp).graphicsLayer { scaleX = if (offset > 0f) -1f else 1f },
                    if (ready) colors.onPrimary else accent)
            }
        }
        Surface(
            modifier = Modifier.graphicsLayer { translationX = offset }
                .pointerInput(entry.id) { detectTapGestures(onLongPress = { currentMenu() }) },
            shape = shape,
            color = if (outgoing) colors.primaryContainer else colors.surfaceContainerLowest,
            contentColor = if (outgoing) colors.onPrimaryContainer else colors.onSurface,
            border = if (outgoing) null else BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(Modifier.padding(start = 12.dp, end = 9.dp, top = 10.dp)) {
                if (author != null) Text(author, color = accent, style = MaterialTheme.typography.labelLarge)
                if (entry.forwarded) Text("Пересланное сообщение", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium)
                if (quoted != null && quotedAuthor != null) {
                    Surface(
                        modifier = Modifier.padding(bottom = 5.dp).clickable(role = SemanticRole.Button,
                            onClickLabel = "Перейти к исходному сообщению") { onJump(quoted.id) },
                        shape = MaterialTheme.shapes.small,
                        color = if (outgoing) colors.surface.copy(alpha = .55f) else colors.surfaceContainer,
                    ) {
                        Column(Modifier.heightIn(min = 52.dp).padding(horizontal = 9.dp, vertical = 5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                ChatReplyIcon(Modifier.size(14.dp), accent)
                                Text(quotedAuthor, color = accent, style = MaterialTheme.typography.labelMedium)
                            }
                            Text(quoted.body, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Text(entry.body, style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onReply, modifier = Modifier.sizeIn(minWidth = 52.dp, minHeight = 52.dp),
                        contentPadding = PaddingValues(horizontal = 3.dp, vertical = 0.dp)) {
                        ChatReplyIcon(Modifier.size(16.dp), accent)
                        Spacer(Modifier.width(5.dp))
                        Text("Ответить", color = accent, style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(onClick = onMenu, modifier = Modifier.size(52.dp)) {
                        Canvas(Modifier.size(19.dp).semantics { contentDescription = "Действия с сообщением" }) {
                            for (x in listOf(.20f, .50f, .80f)) {
                                drawCircle(accent, radius = 1.75.dp.toPx(), center = Offset(size.width * x, size.height / 2))
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(end = 2.dp)) {
                        Text(time, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (outgoing) ReadMark(entry.readAt != null, accent)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChatReplyIcon(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * .86f, h * .78f)
            cubicTo(w * .80f, h * .49f, w * .62f, h * .40f, w * .21f, h * .40f)
            moveTo(w * .46f, h * .17f)
            lineTo(w * .19f, h * .40f)
            lineTo(w * .46f, h * .65f)
        }
        drawPath(path, tint, style = Stroke(width = 1.85.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun ReadMark(read: Boolean, color: Color) {
    Canvas(Modifier.size(width = 17.dp, height = 13.dp).semantics {
        contentDescription = if (read) "Прочитано" else "Отправлено"
    }) {
        val start = Offset(size.width * .05f, size.height * .50f)
        val middle = Offset(size.width * .28f, size.height * .75f)
        val end = Offset(size.width * .68f, size.height * .21f)
        val stroke = 1.5.dp.toPx()
        drawLine(color, start, middle, stroke, StrokeCap.Round)
        drawLine(color, middle, end, stroke, StrokeCap.Round)
        if (read) {
            val shift = Offset(size.width * .25f, 0f)
            val secondStart = Offset(size.width * .44f, size.height * .65f)
            drawLine(color, secondStart, middle + shift, stroke, StrokeCap.Round)
            drawLine(color, middle + shift, end + shift, stroke, StrokeCap.Round)
        }
    }
}
