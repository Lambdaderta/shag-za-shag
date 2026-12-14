package ru.shagzashagom

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.time.Clock
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(AndroidJUnit4::class)
class ChatInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun tapAndSwipeSupportQuotingSendingAndCancelling() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "chat-interaction-${UUID.randomUUID()}.db"
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val clock = Clock.systemDefaultZone()
        val owner = "test-owner-for-chat-interactions"
        val ownerHash = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        val password = "StepByStep!2026"
        val conversation = Conversation("patient")
        val question = "Как прошло занятие с полотенцем?"
        val answer = "Удалось сложить самостоятельно."
        try {
            Store(context, clock, database, key, adminSetupHash = ownerHash, legacyTestFixture = true).use { store ->
                store.setUpAdmin("chat-admin", password, "Администратор теста", owner)
                store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
                store.logout()
                store.login("specialist", password)
                store.send(conversation, question)
                val original = store.messages(conversation).single()
                store.logout()
                store.login("patient", password)

                val activity = compose.activity
                compose.setContent {
                    ShagTheme(activity) {
                        Surface(Modifier.fillMaxSize()) { ChatScreen(store, conversation, onBack = {}) }
                    }
                }
                val source = compose.onNodeWithTag("chat-message-${original.id}", useUnmergedTree = true)
                val input = compose.onNode(hasSetTextAction())
                val cancel = compose.onNodeWithContentDescription("Отменить ответ")
                val send = compose.onNodeWithContentDescription("Отправить сообщение")
                source.assertIsDisplayed()
                input.performTextInput(answer)

                val replyAction = (hasText("Ответить") or hasContentDescription("Ответить")) and hasClickAction()
                compose.onNode(replyAction).assertIsDisplayed().performClick()
                input.assertTextContains(answer)
                cancel.assertIsDisplayed().performClick()
                cancel.assertDoesNotExist()
                input.assertTextContains(answer)

                source.performTouchInput { swipe(center, center - Offset(12.dp.toPx(), 0f)) }
                cancel.assertDoesNotExist()
                source.performTouchInput {
                    swipe(Offset(center.x, height * .85f), Offset(center.x, height * .15f))
                }
                cancel.assertDoesNotExist()
                source.performTouchInput {
                    swipe(Offset(width * .85f, center.y), Offset(width * .1f, center.y))
                }
                cancel.assertIsDisplayed()
                input.assertTextContains(answer)
                send.performTouchInput { click() }
                cancel.assertDoesNotExist()
                send.assertIsNotEnabled()

                Store(context, clock, database, key).use { reopened ->
                    val messages = reopened.messages(conversation)
                    assertEquals(2, messages.size)
                    val sent = messages.single { it.body == answer }
                    assertEquals(original.id, sent.replyTo)
                    val insideSentBubble = hasAnyAncestor(hasTestTag("chat-message-${sent.id}"))
                    compose.onNode(hasText(question) and insideSentBubble, useUnmergedTree = true).assertIsDisplayed()
                }

                val followUp = "На сегодня всё."
                input.performTextInput(followUp)
                send.performTouchInput { swipe(center, center - Offset(0f, 16.dp.toPx())) }
                input.assertTextContains(followUp)
                send.performTouchInput {
                    down(Offset(center.x, height * .9f))
                    moveBy(Offset(0f, -40.dp.toPx()))
                    this.cancel()
                }
                input.assertTextContains(followUp)
                assertEquals(2, store.messages(conversation).size)
                send.performTouchInput {
                    val start = Offset(center.x, height * .9f)
                    swipe(start, start - Offset(0f, 40.dp.toPx()))
                }
                send.assertIsNotEnabled()
                input.performTextInput("   ")
                send.assertIsNotEnabled()
                send.performTouchInput {
                    val start = Offset(center.x, height * .9f)
                    swipe(start, start - Offset(0f, 40.dp.toPx()))
                }
                compose.waitForIdle()
                Store(context, clock, database, key).use { reopened ->
                    val persisted = reopened.messages(conversation)
                    assertEquals(3, persisted.size)
                    assertNull(persisted.single { it.body == followUp }.replyTo)
                }
            }
        } finally {
            context.deleteDatabase(database)
        }
    }
}
