package ru.shagzashagom

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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
class SpecialistReviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun withReview(answers: Map<Int, Int>, test: (Store, Assessment) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "specialist-review-${UUID.randomUUID()}.db"
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val owner = "test-owner-for-specialist-review"
        val ownerHash = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        val password = "StepByStep!2026"
        val patient = "patient"
        try {
            Store(context, Clock.systemDefaultZone(), database, key,
                adminSetupHash = ownerHash, legacyTestFixture = true).use { store ->
                store.setUpAdmin("review-admin", password, "Администратор теста", owner)
                store.setSpecialistStatus(store.specialistAccounts().single().key, SpecialistStatus.ACTIVE)
                store.logout()
                store.login(patient, password)
                store.savePatient(store.patient(patient).copy(age = 60))
                val original = store.saveAssessment(patient, answers, emptyMap(), "", false,
                    unavailable = (1..31).toSet() - answers.keys)
                store.logout()
                store.login("specialist", password)

                val activity = compose.activity
                compose.setContent {
                    ShagTheme(activity) {
                        Surface(Modifier.fillMaxSize()) {
                            AssessmentScreen(store, patient, Role.SPECIALIST, onSaved = {})
                        }
                    }
                }
                compose.onNodeWithText("Оценить ответы").performScrollTo().performClick()
                test(store, original)
            }
        } finally {
            context.deleteDatabase(database)
        }
    }

    private fun confirmAndSave(store: Store, original: Assessment): Assessment {
        compose.onNodeWithText("Я провёл оценивание по методике").performScrollTo().performClick()
        compose.onNodeWithText("Сохранить оценку").performScrollTo().performClick()
        compose.onNodeWithText("Сохранить").performClick()
        compose.waitForIdle()
        val records = store.assessments(original.patientId)
        assertEquals(2, records.size)
        assertEquals(original, records.single { it.id == original.id })
        val review = records.single { it.confirmed }
        assertEquals(original.id, review.sourceId)
        return review
    }

    @Test
    fun partialReviewKeepsPatientAnswersAndRequiresReasonAndConfirmation() {
        val reason = "На встрече успели оценить только первый пункт."
        val conclusion = "По первому пункту нужна помощь."
        val answers = (1..30).associateWith { if (it == 1) 3 else 2 }
        withReview(answers) { store, original ->
            val list = compose.onNode(hasScrollToIndexAction())
            val answer = compose.onNodeWithText("Ответ пациента · 3 — Самостоятельно", substring = true)
            list.performScrollToNode(hasText("Выставить балл"))
            answer.performScrollTo().assertIsDisplayed()
            compose.onAllNodesWithText("Выставить балл")[0].performScrollTo().performClick()
            compose.onNodeWithText("1 — Нужна помощь").performClick()
            answer.performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Моя оценка · 1 — Нужна помощь").performScrollTo().assertIsDisplayed()

            compose.onNodeWithText("К итогу").performClick()
            compose.onNodeWithText("Заключение специалиста").performScrollTo().performTextInput(conclusion)
            val save = compose.onNodeWithText("Сохранить оценку")
            save.performScrollTo().performClick()
            compose.onNodeWithText("Укажите причину отсутствия полной оценки.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Причина отсутствия полной оценки").performScrollTo().performTextInput(reason)
            save.performScrollTo().performClick()
            compose.onNodeWithText("Подтвердите проведение оценки по методике.").performScrollTo().assertIsDisplayed()
            assertEquals(listOf(original), store.assessments(original.patientId))
            val review = confirmAndSave(store, original)
            assertEquals(mapOf(1 to 1), review.scores)
            assertNull(review.total)
            assertEquals(reason, review.reason)
            assertEquals(conclusion, review.conclusion)
        }
    }

    @Test
    fun completeReviewShowsTotalConclusionAndBothSetsOfAnswers() {
        val conclusion = "На встрече оценили все пункты."
        val answers = (1..31).associateWith { if (it == 1) 1 else 2 }
        withReview(answers) { store, original ->
            val list = compose.onNode(hasScrollToIndexAction())
            // Index zero is the heading. The 31 questions are followed by the summary.
            for (id in 1..31) {
                list.performScrollToIndex(id)
                compose.onNodeWithTag("review-score-$id").performScrollTo().performClick()
                compose.onNodeWithText("3 — Самостоятельно").performClick()
            }
            list.performScrollToIndex(32)
            compose.onNodeWithText("Итог — 93 из 93").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Причина отсутствия полной оценки").assertDoesNotExist()
            compose.onNodeWithText("Заключение специалиста").performScrollTo().performTextInput(conclusion)
            val review = confirmAndSave(store, original)
            assertEquals(93, review.total)
            assertEquals(answers.keys.associateWith { 3 }, review.scores)
            assertEquals(conclusion, review.conclusion)

            compose.onNodeWithText("Итог — 93 из 93").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(conclusion).performScrollTo().assertIsDisplayed()
            val savedScores = compose.onAllNodesWithText("Оценка специалиста · 3 — Самостоятельно")
            savedScores.assertCountEquals(31)
            savedScores[0].performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Ответ пациента · 1 — Нужна помощь").assertIsDisplayed()
        }
    }
}
