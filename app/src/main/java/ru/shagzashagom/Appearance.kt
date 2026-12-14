package ru.shagzashagom

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.view.WindowCompat

internal enum class Appearance(val label: String) {
    SYSTEM("Как в системе"), LIGHT("Светлая"), DARK("Тёмная");

    fun useDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromSetting(value: String?): Appearance = entries.firstOrNull { it.name == value } ?: SYSTEM
    }
}

private val lightColors = lightColorScheme(
    primary = Color(0xFF285642), onPrimary = Color(0xFFFFFCF4),
    primaryContainer = Color(0xFFDCE8D9), onPrimaryContainer = Color(0xFF193E2D),
    secondary = Color(0xFF8E472D), onSecondary = Color(0xFFFFFAF3),
    secondaryContainer = Color(0xFFF6E1D1), onSecondaryContainer = Color(0xFF5E301F),
    tertiary = Color(0xFF52616B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDEE6E8), onTertiaryContainer = Color(0xFF2E424B),
    background = Color(0xFFFAF8F1), onBackground = Color(0xFF222A24),
    surface = Color(0xFFFAF8F1), onSurface = Color(0xFF222A24),
    surfaceVariant = Color(0xFFEFEFE4), onSurfaceVariant = Color(0xFF525B50),
    surfaceContainerLowest = Color(0xFFFFFEF8), surfaceContainerLow = Color(0xFFF7F5ED),
    surfaceContainer = Color(0xFFF0EFE5), surfaceContainerHigh = Color(0xFFEAE9DC),
    surfaceContainerHighest = Color(0xFFE4E5D8), outline = Color(0xFF757D70), outlineVariant = Color(0xFFCFD1C3),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFFABD5B6), onPrimary = Color(0xFF123723),
    primaryContainer = Color(0xFF284937), onPrimaryContainer = Color(0xFFD4EAD6),
    secondary = Color(0xFFEDB392), onSecondary = Color(0xFF482515),
    secondaryContainer = Color(0xFF563729), onSecondaryContainer = Color(0xFFFFD9C3),
    tertiary = Color(0xFFB4CAD2), onTertiary = Color(0xFF21343C),
    tertiaryContainer = Color(0xFF374950), onTertiaryContainer = Color(0xFFD8E7EB),
    background = Color(0xFF171C18), onBackground = Color(0xFFF0F1E7),
    surface = Color(0xFF171C18), onSurface = Color(0xFFF0F1E7),
    surfaceVariant = Color(0xFF2F352E), onSurfaceVariant = Color(0xFFC1C7B9),
    surfaceContainerLowest = Color(0xFF131813), surfaceContainerLow = Color(0xFF1B211B),
    surfaceContainer = Color(0xFF232A23), surfaceContainerHigh = Color(0xFF2B322B),
    surfaceContainerHighest = Color(0xFF343B32), outline = Color(0xFF9DA797), outlineVariant = Color(0xFF495347),
)

private val journalShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp)
)

private val readableType = Typography().let {
    it.copy(
        headlineMedium = it.headlineMedium.copy(fontFamily = FontFamily.Serif, fontSize = 36.sp, lineHeight = 41.sp, letterSpacing = (-0.7).sp),
        titleLarge = it.titleLarge.copy(fontFamily = FontFamily.Serif, fontSize = 25.sp, lineHeight = 30.sp),
        titleMedium = it.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = it.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
        bodyMedium = it.bodyMedium.copy(fontSize = 16.sp, lineHeight = 23.sp),
        labelLarge = it.labelLarge.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
        labelMedium = it.labelMedium.copy(fontSize = 14.sp, lineHeight = 19.sp)
    )
}

private class AppearanceSetting(val choice: Appearance, val change: (Appearance) -> Unit)
private val localAppearance = staticCompositionLocalOf { AppearanceSetting(Appearance.SYSTEM) {} }
internal val LocalDarkAppearance = staticCompositionLocalOf { false }

@Composable
internal fun AppLogo(modifier: Modifier) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val dark = LocalDarkAppearance.current
    val logo = remember(context, configuration, dark) {
        // The diary can use a different appearance from the Android launcher.
        val mode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val override = Configuration(configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        }
        val resources = context.createConfigurationContext(override).resources
        ImageVector.vectorResource(null, resources, R.drawable.ic_steps)
    }
    Image(logo, contentDescription = null, modifier = modifier)
}

@Composable
internal fun ShagTheme(activity: Activity, content: @Composable () -> Unit) {
    val preferences = remember(activity) { activity.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    var choice by remember(preferences) { mutableStateOf(Appearance.fromSetting(preferences.getString("theme", null))) }
    val dark = choice.useDark(isSystemInDarkTheme())
    SideEffect {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }
    CompositionLocalProvider(
        localAppearance provides AppearanceSetting(choice) {
            preferences.edit { putString("theme", it.name) }
            choice = it
        },
        LocalDarkAppearance provides dark,
    ) {
        MaterialTheme(colorScheme = if (dark) darkColors else lightColors, typography = readableType, shapes = journalShapes, content = content)
    }
}

@Composable
internal fun AppearancePanel() {
    val setting = localAppearance.current
    Panel {
        Text("Оформление", style = MaterialTheme.typography.titleLarge)
        Column(Modifier.selectableGroup()) {
            for (choice in Appearance.entries) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(setting.choice == choice, role = SemanticRole.RadioButton) { setting.change(choice) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RadioButton(selected = setting.choice == choice, onClick = null)
                    Text(choice.label)
                }
            }
        }
    }
}
