package ru.shagzashagom

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class DemoNavigationTest {
    // Database reads finish on IO. Queue recomposition for the UI thread that advances the test clock.
    @get:Rule val compose = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())

    private fun awaitText(label: String) {
        compose.waitUntil(60_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    @Test
    fun demoPatientAndSpecialistCanOpenTheSamePatientsWork() {
        awaitText("Посмотреть демоверсию")
        click("Посмотреть демоверсию")
        awaitText("Кабинет пациента")
        click("Кабинет пациента")
        awaitText("Расписание занятий")
        click("Расписание занятий")
        awaitText("Сложить полотенце")
        click("Сложить полотенце")
        awaitText("К расписанию")
        compose.onNodeWithText("Главная").performClick()
        compose.onNodeWithText("Сменить роль").performClick()
        click("Кабинет специалиста")
        awaitText("Поиск по ФИО")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Анна Лебедева"))
        compose.onNodeWithText("Анна Лебедева").performClick()
        awaitText("Отчёты о занятиях")
        click("Отчёты о занятиях")
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("На проверку (", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Анна Лебедева").assertExists()
    }
}
