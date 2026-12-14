package ru.shagzashagom

import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class InitialAssessmentFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun awaitText(label: String) {
        compose.waitUntil(60_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun enter(label: String, value: String) {
        compose.onNodeWithText(label).performScrollTo().performTextInput(value)
    }

    @Test
    fun darkThemeSurvivesActivityRecreation() {
        awaitText("Оформление")
        click("Оформление")
        click("Тёмная")
        compose.onNodeWithText("Тёмная").assertIsSelected()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Тёмная").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Тёмная").assertIsSelected()
        click("Как в системе")
        click("Назад")
    }

    @Test
    fun registeredPatientCanSaveProfileAndSubmitACompletePreliminarySurvey() {
        awaitText("Войти как пациент")
        compose.runOnIdle {
            assertEquals(0, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        }
        click("Войти как пациент")
        click("Создать аккаунт")
        enter("Фамилия, имя и отчество", "Тестовый Пациент")
        enter("Логин", "qa_" + UUID.randomUUID().toString().take(12))
        enter("Пароль", "TestingOnly!42")
        click("Зарегистрироваться")
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Открыть анкету").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Задания").assertIsNotEnabled()
        click("Открыть анкету")
        enter("Возраст на дату заполнения", "49")
        val eventDate = compose.onNodeWithText("Дата события (если известна)")
        for (digit in "29022024") eventDate.performScrollTo().performTextInput(digit.toString())
        eventDate.assertTextContains("29.02.2024")
        click("Сохранить анкету")
        compose.onNodeWithText("Первичный опрос Ривермид").assertIsDisplayed()
        compose.onNodeWithText("Настройки").performClick()
        click("Редактировать анкету")
        eventDate.assertTextContains("29.02.2024")
        click("Сохранить анкету")
        compose.onNodeWithText("Задания").assertIsNotEnabled()
        click("Заполнить опрос")
        click("Заполнить опрос")
        repeat(31) { index ->
            click(if (index == 0) "Не могу ответить" else "Справляюсь самостоятельно")
            click(if (index == 30) "Отправить предварительный опрос" else "Следующий пункт")
        }
        compose.onNodeWithText("Задания на сегодня").assertIsDisplayed()
        compose.onNodeWithText("Настройки").performClick()
        click("Выйти из аккаунта")
    }
}
